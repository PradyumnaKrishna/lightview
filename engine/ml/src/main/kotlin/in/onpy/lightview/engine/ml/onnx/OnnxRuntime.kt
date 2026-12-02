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
import `in`.onpy.lightview.engine.work.Placement
import java.io.File
import java.nio.FloatBuffer

/**
 * The core's [ModelRuntime] on ONNX Runtime: People's detector and matcher run here, on the CPU
 * unless [acceleration] asks for XNNPACK. The image encoder arrives with Photo search; until then
 * [roles] leaves it out, and the Analysis stage doesn't analyse for it.
 */
class OnnxRuntime(private val acceleration: Acceleration = Acceleration.Never) : ModelRuntime {
    override val roles: Set<Role> = setOf(Role.FaceDetector, Role.FaceEmbedder)

    override fun faceDetector(model: Model, file: File): Inferred<FaceDetector> =
        OnnxModel.open(file, acceleration.threading(model)).map { ScrfdDetector(model, it) }

    override fun faceEmbedder(model: Model, file: File): Inferred<FaceEmbedder> =
        OnnxModel.open(file, model, acceleration).map { ArcFaceEmbedder(model, it) }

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
 * How a model's sessions use the phone: their [threading], and whether they run under XNNPACK
 * and how that went. XNNPACK is never asked for a detector: it was slower and aborted loading
 * SCRFD on a Pixel.
 */
interface Acceleration {
    /** The threads a session of [model] opening now runs with; asked once per session. */
    fun threading(model: Model): Threading = Threading.Default

    /** A session of [model] is opening: whether it adds XNNPACK. [closed] follows once it closes. */
    fun opening(model: Model): Boolean

    /** XNNPACK failed to open or run [model] ([why]); the session runs on the CPU from now on. */
    fun refused(model: Model, why: String)

    /** The session [opening] heard of has closed. */
    fun closed(model: Model)

    companion object {
        val Never =
            object : Acceleration {
                override fun opening(model: Model) = false

                override fun refused(model: Model, why: String) = Unit

                override fun closed(model: Model) = Unit
            }
    }
}

/**
 * How a session's threads use the cores: [threads] of them, and how they wait for work ([spin]).
 * Results are the same either way.
 */
data class Threading(val threads: Int, val spin: Spin) {
    /**
     * How long an idle pool thread spins before it sleeps. On a mid-range phone, on battery and on the
     * charger: in a background job held to four little cores, [Off] was fastest and cheapest (any
     * spinning thread takes the time the others need: 35–50 % slower spinning without limit); in
     * front, [Short] kept spinning's speed with det_500m and beat it with det_10g, for 10–25 % less
     * CPU, while [Off] was 40 % slower with det_500m.
     */
    enum class Spin {
        /** Spin at most 1 ms, backing off: ONNX Runtime's best in its own benchmark. */
        Short,
        Off,
    }

    companion object {
        /** The phones' big and middle cores, measured best on both, as on screen. */
        val Default = Threading(4, Spin.Short)

        /** For a session opening where [placement] says the process runs: no more threads than its cores. */
        fun at(placement: Placement) =
            Threading(
                minOf(Default.threads, placement.cores ?: Default.threads),
                if (placement.inFront) Spin.Short else Spin.Off,
            )
    }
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

    /**
     * Runs the model on [data] as float input [input] of [shape] (NCHW), giving each of
     * [outputs] flattened, in order.
     */
    fun run(input: String, data: FloatArray, shape: LongArray, outputs: List<String>): Inferred<List<FloatArray>> =
        broken { outputs(input, data, shape, outputs) }

    internal fun outputs(input: String, data: FloatArray, shape: LongArray, outputs: List<String>): List<FloatArray> {
        val heard = heard
        if (heard?.xnnpack != true) return infer(input, data, shape, outputs)
        return try {
            infer(input, data, shape, outputs)
        } catch (e: OrtException) {
            heard.xnnpack = false
            heard.acceleration.refused(heard.model, "${e.code}: ${e.message}")
            session?.close()
            // A reopen that fails must not leave a closed session for close() to close again.
            session = null
            session = ENV.createSession(file.path, options(xnnpack = false, threading))
            infer(input, data, shape, outputs)
        }
    }

    private fun infer(input: String, data: FloatArray, shape: LongArray, outputs: List<String>): List<FloatArray> =
        OnnxTensor.createTensor(ENV, FloatBuffer.wrap(data), shape).use { tensor ->
            checkNotNull(session) { "Closed" }.run(mapOf(input to tensor), outputs.toSet()).use { result ->
                outputs.map { name ->
                    val value = result.get(name).orElseThrow() as OnnxTensor
                    FloatArray(value.floatBuffer.remaining()).also { value.floatBuffer.get(it) }
                }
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

        fun open(file: File, threading: Threading): Inferred<OnnxModel> =
            broken {
                OnnxModel(
                    file,
                    ENV.createSession(file.path, options(xnnpack = false, threading)),
                    null,
                    threading,
                )
            }

        internal fun open(file: File, model: Model, acceleration: Acceleration): Inferred<OnnxModel> {
            val threading = acceleration.threading(model)
            val heard = Heard(model, acceleration, acceleration.opening(model))
            if (heard.xnnpack) {
                try {
                    val session = ENV.createSession(file.path, options(xnnpack = true, threading))
                    return Inferred.Done(OnnxModel(file, session, heard, threading))
                } catch (e: OrtException) {
                    heard.xnnpack = false
                    acceleration.refused(model, "${e.code}: ${e.message}")
                }
            }
            return broken {
                OnnxModel(file, ENV.createSession(file.path, options(xnnpack = false, threading)), heard, threading)
            }.also { if (it !is Inferred.Done) acceleration.closed(model) }
        }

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
