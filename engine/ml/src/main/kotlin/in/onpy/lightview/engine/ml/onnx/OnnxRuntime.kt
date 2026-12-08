// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml.onnx

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtSession
import `in`.onpy.lightview.engine.ml.Acceleration
import `in`.onpy.lightview.engine.ml.Detection
import `in`.onpy.lightview.engine.ml.FaceDetector
import `in`.onpy.lightview.engine.ml.FaceEmbedder
import `in`.onpy.lightview.engine.ml.ImageEncoder
import `in`.onpy.lightview.engine.ml.Inferred
import `in`.onpy.lightview.engine.ml.Model
import `in`.onpy.lightview.engine.ml.ModelRuntime
import `in`.onpy.lightview.engine.ml.Pixels
import `in`.onpy.lightview.engine.ml.Role
import `in`.onpy.lightview.engine.ml.Scrfd
import `in`.onpy.lightview.engine.ml.TextEncoder
import `in`.onpy.lightview.engine.ml.Threading
import `in`.onpy.lightview.engine.ml.map
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer

/** People's models and Photo search's text encoder; its image encoder runs on LiteRT. */
class OnnxRuntime(private val acceleration: Acceleration) : ModelRuntime {
    override val roles: Set<Role> = setOf(Role.FaceDetector, Role.FaceEmbedder, Role.TextEncoder)

    override fun faceDetector(model: Model, file: File): Inferred<FaceDetector> =
        OnnxModel.open(file, model, acceleration).map { ScrfdDetector(model, it) }

    override fun faceEmbedder(model: Model, file: File): Inferred<FaceEmbedder> =
        OnnxModel.open(file, model, acceleration).map { ArcFaceEmbedder(model, it) }

    override fun imageEncoder(model: Model, file: File): Inferred<ImageEncoder> =
        Inferred.ModelBroken("ONNX Runtime has no runner for ${Role.ImageEncoder}")

    override fun textEncoder(model: Model, file: File): Inferred<TextEncoder> =
        OnnxModel.open(file, model, acceleration).map { OnnxTextEncoder(model, it) }
}

internal class OnnxTextEncoder(override val model: Model, private val session: OnnxModel) : TextEncoder {
    private val contract = model.text

    override fun encode(ids: IntArray): Inferred<FloatArray> {
        require(ids.size == contract.length) { "A query is ${contract.length} token IDs" }
        return broken {
            val input = LongArray(ids.size) { ids[it].toLong() }
            session
                .outputs(
                    contract.input,
                    input,
                    longArrayOf(1, contract.length.toLong()),
                    listOf(contract.output),
                ).single()
        }
    }

    override fun close() = session.close()
}

internal class ScrfdDetector(override val model: Model, private val session: OnnxModel) : FaceDetector {
    private val contract = model.image
    private val scrfd = Scrfd(contract)

    override fun detect(image: Pixels): Inferred<Detection> =
        broken {
            val shape = longArrayOf(1, 3, contract.height.toLong(), contract.width.toLong())
            scrfd.decode(session.outputs(contract.input, scrfd.input(image), shape, contract.outputs), image)
        }

    override fun close() = session.close()
}

// Vectors come out as the model gives them, not unit length.
internal class ArcFaceEmbedder(override val model: Model, private val session: OnnxModel) : FaceEmbedder {
    private val contract = model.image

    override fun embed(chips: List<Pixels>): Inferred<List<FloatArray>> =
        broken {
            if (chips.isEmpty()) return@broken emptyList()
            val side = contract.width
            val plane = side * side
            val input = FloatArray(chips.size * 3 * plane)
            for ((n, chip) in chips.withIndex()) {
                require(chip.width == side && chip.height == side) { "A chip must be $side px" }
                for (i in 0 until plane) {
                    for (c in 0 until 3) {
                        input[(n * 3 + c) * plane + i] =
                            ((chip.rgb[i * 3 + c].toInt() and 0xFF) - contract.mean) / contract.std
                    }
                }
            }
            val shape = longArrayOf(chips.size.toLong(), 3, side.toLong(), side.toLong())
            val flat = session.outputs(contract.input, input, shape, contract.outputs).single()
            val d = contract.dimension
            List(chips.size) { n -> flat.copyOfRange(n * d, n * d + d) }
        }

    override fun close() = session.close()
}

/**
 * An accelerated session that fails a run is reopened on the CPU and runs again there. Use from one
 * thread at a time.
 */
class OnnxModel private constructor(
    private val file: File,
    private var session: OrtSession?,
    private var heard: Heard?,
    private val threading: Threading,
) : AutoCloseable {
    private class Heard(val model: Model, val acceleration: Acceleration, var xnnpack: Boolean)

    internal fun outputs(input: String, data: FloatArray, shape: LongArray, outputs: List<String>): List<FloatArray> =
        retried { infer(input, outputs) { OnnxTensor.createTensor(ENV, direct(data), shape) } }

    // A few token IDs: ONNX Runtime's copy of a heap buffer costs nothing.
    internal fun outputs(input: String, ids: LongArray, shape: LongArray, outputs: List<String>): List<FloatArray> =
        retried { infer(input, outputs) { OnnxTensor.createTensor(ENV, LongBuffer.wrap(ids), shape) } }

    private fun retried(infer: () -> List<FloatArray>): List<FloatArray> {
        val heard = heard
        if (heard?.xnnpack != true) return infer()
        return try {
            infer()
        } catch (e: OrtException) {
            heard.xnnpack = false
            heard.acceleration.refused(heard.model, "${e.code}: ${e.message}")
            session?.close()
            // A reopen that fails must not leave a closed session for close() to close again.
            session = null
            session = createSession(file, xnnpack = false, threading)
            infer()
        }
    }

    private var held: FloatBuffer? = null

    /** A heap buffer would make ONNX Runtime copy it into native memory on every run. */
    private fun direct(data: FloatArray): FloatBuffer {
        val buffer =
            held?.takeIf { it.capacity() >= data.size }
                ?: ByteBuffer
                    .allocateDirect(data.size * Float.SIZE_BYTES)
                    .order(ByteOrder.nativeOrder())
                    .asFloatBuffer()
                    .also { held = it }
        buffer.clear()
        buffer.put(data).flip()
        return buffer
    }

    private fun infer(input: String, outputs: List<String>, tensor: () -> OnnxTensor): List<FloatArray> =
        tensor().use { tensor ->
            checkNotNull(session) { "Closed" }.run(mapOf(input to tensor), outputs.toSet()).use { result ->
                // floatBuffer copies the output into a new heap buffer on each call: read it once.
                outputs.map { name -> (result.get(name).orElseThrow() as OnnxTensor).floatBuffer.array() }
            }
        }

    override fun close() {
        session?.close()
        session = null
        heard?.let {
            heard = null
            it.acceleration.closed(it.model)
        }
    }

    companion object {
        // ONNX Runtime's telemetry is off: inference stays on the phone, and so does what it learns.
        private val ENV: OrtEnvironment by lazy { OrtEnvironment.getEnvironment().apply { setTelemetry(false) } }

        internal fun open(file: File, model: Model, acceleration: Acceleration): Inferred<OnnxModel> {
            val threading = acceleration.threading(model)
            val heard = Heard(model, acceleration, acceleration.accelerates(model))
            if (heard.xnnpack) {
                try {
                    val session = createSession(file, xnnpack = true, threading)
                    return Inferred.Done(OnnxModel(file, session, heard, threading))
                } catch (e: OrtException) {
                    heard.xnnpack = false
                    acceleration.refused(model, "${e.code}: ${e.message}")
                }
            }
            return broken {
                OnnxModel(file, createSession(file, xnnpack = false, threading), heard, threading)
            }.also { if (it !is Inferred.Done) acceleration.closed(model) }
        }

        private fun createSession(file: File, xnnpack: Boolean, threading: Threading): OrtSession =
            options(xnnpack, threading).use { ENV.createSession(file.path, it) }

        // XNNPACK runs its own thread pool; ORT's single thread has nothing to spin for, as its XNNPACK guide says.
        internal fun options(xnnpack: Boolean, threading: Threading) =
            OrtSession.SessionOptions().apply {
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                if (xnnpack || threading.spin == Threading.Spin.Off) {
                    addConfigEntry("session.intra_op.allow_spinning", "0")
                } else {
                    addConfigEntry("session.intra_op.spin_duration_us", "1000")
                    addConfigEntry("session.intra_op.spin_backoff_max", "8")
                }
                if (xnnpack) {
                    setIntraOpNumThreads(1)
                    addXnnpack(mapOf("intra_op_num_threads" to threading.threads.toString()))
                } else {
                    setIntraOpNumThreads(threading.threads)
                }
            }
    }
}

/**
 * Inputs are made to the contract's fixed shape, so a load or run failure is the model's, never
 * one photo's. Errors (a native crash, memory) are left to end the process, so attempts count them.
 */
internal inline fun <T> broken(block: () -> T): Inferred<T> =
    try {
        Inferred.Done(block())
    } catch (e: OrtException) {
        Inferred.ModelBroken("${e.code}: ${e.message}")
    }
