// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml.onnx

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtSession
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
import `in`.onpy.lightview.engine.ml.map
import java.io.File
import java.nio.FloatBuffer

/**
 * The core's [ModelRuntime] on ONNX Runtime, CPU only: People's detector and matcher run here.
 * The image encoder arrives with Photo search; until then [roles] leaves it out, and the
 * Analysis stage doesn't analyse for it.
 */
class OnnxRuntime : ModelRuntime {
    override val roles: Set<Role> = setOf(Role.FaceDetector, Role.FaceEmbedder)

    override fun faceDetector(model: Model, file: File): Inferred<FaceDetector> =
        OnnxModel.open(file).map { ScrfdDetector(model, it) }

    override fun faceEmbedder(model: Model, file: File): Inferred<FaceEmbedder> =
        OnnxModel.open(file).map { ArcFaceEmbedder(model, it) }

    override fun imageEncoder(model: Model, file: File): Inferred<ImageEncoder> =
        Inferred.ModelBroken("No runner for ${Role.ImageEncoder} in this build")
}

internal class ScrfdDetector(override val model: Model, private val session: OnnxModel) : FaceDetector {
    private val contract = model.contract
    private val scrfd = Scrfd(contract, Scrfd.FLOOR)

    override fun detect(image: Pixels): Inferred<Detection> =
        broken {
            val shape = longArrayOf(1, 3, contract.height.toLong(), contract.width.toLong())
            scrfd.decode(session.outputs(contract.input, scrfd.input(image), shape, contract.outputs), image)
        }

    override fun close() = session.close()
}

// Vectors come out as the model gives them, not unit length.
internal class ArcFaceEmbedder(override val model: Model, private val session: OnnxModel) : FaceEmbedder {
    private val contract = model.contract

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
 * One model file loaded into an ONNX Runtime session: CPU, [THREADS] threads, no other
 * execution provider (XNNPACK was slower and aborted loading SCRFD on a Pixel). Use from one
 * thread at a time; [close] frees the session.
 */
class OnnxModel private constructor(private val session: OrtSession) : AutoCloseable {
    /**
     * Runs the model on [data] as float input [input] of [shape] (NCHW), giving each of
     * [outputs] flattened, in order.
     */
    fun run(input: String, data: FloatArray, shape: LongArray, outputs: List<String>): Inferred<List<FloatArray>> =
        broken { outputs(input, data, shape, outputs) }

    internal fun outputs(input: String, data: FloatArray, shape: LongArray, outputs: List<String>): List<FloatArray> =
        OnnxTensor.createTensor(ENV, FloatBuffer.wrap(data), shape).use { tensor ->
            session.run(mapOf(input to tensor), outputs.toSet()).use { result ->
                outputs.map { name ->
                    val value = result.get(name).orElseThrow() as OnnxTensor
                    FloatArray(value.floatBuffer.remaining()).also { value.floatBuffer.get(it) }
                }
            }
        }

    override fun close() = session.close()

    companion object {
        /** Threads per session: the phones' big and middle cores, measured best on both. */
        const val THREADS = 4

        // ONNX Runtime's telemetry is off: inference stays on the phone, and so does what it learns.
        private val ENV: OrtEnvironment by lazy { OrtEnvironment.getEnvironment().apply { setTelemetry(false) } }

        fun open(file: File): Inferred<OnnxModel> =
            broken {
                val options =
                    OrtSession.SessionOptions().apply {
                        setIntraOpNumThreads(THREADS)
                        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                    }
                OnnxModel(ENV.createSession(file.path, options))
            }
    }
}

/**
 * [block]'s value, or [Inferred.ModelBroken] when it throws: inputs are made to the contract's
 * fixed shape, so a failure to load or run is the model's or the contract's, never one photo's.
 * Errors (a native crash, memory) are left to end the process, so attempts count them.
 */
internal inline fun <T> broken(block: () -> T): Inferred<T> =
    try {
        Inferred.Done(block())
    } catch (e: OrtException) {
        Inferred.ModelBroken("${e.code}: ${e.message}")
    } catch (e: RuntimeException) {
        Inferred.ModelBroken(e.toString())
    }
