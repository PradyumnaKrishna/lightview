// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml.onnx

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtSession
import `in`.onpy.lightview.engine.ml.DetectedFace
import `in`.onpy.lightview.engine.ml.FaceDetector
import `in`.onpy.lightview.engine.ml.FaceEmbedder
import `in`.onpy.lightview.engine.ml.ImageEncoder
import `in`.onpy.lightview.engine.ml.Inferred
import `in`.onpy.lightview.engine.ml.ModelPack
import `in`.onpy.lightview.engine.ml.ModelRuntime
import `in`.onpy.lightview.engine.ml.Pixels
import `in`.onpy.lightview.engine.ml.Role
import `in`.onpy.lightview.engine.ml.Scrfd
import java.io.File
import java.nio.FloatBuffer

/**
 * The core's [ModelRuntime] on ONNX Runtime, CPU only: People's detector and matcher run here.
 * The image encoder arrives with Photo search; until then [roles] leaves it out, and the
 * Analysis stage doesn't analyse for it.
 */
class OnnxRuntime : ModelRuntime {
    override val roles: Set<Role> = setOf(Role.FaceDetector, Role.FaceEmbedder)

    override fun faceDetector(pack: ModelPack, file: File): Inferred<FaceDetector> =
        when (val model = OnnxModel.open(file)) {
            is Inferred.Done -> Inferred.Done(ScrfdDetector(pack, model.value))
            is Inferred.ModelBroken -> model
            is Inferred.InputRejected -> model
        }

    override fun faceEmbedder(pack: ModelPack, file: File): Inferred<FaceEmbedder> =
        when (val model = OnnxModel.open(file)) {
            is Inferred.Done -> Inferred.Done(MobileFaceNetEmbedder(pack, model.value))
            is Inferred.ModelBroken -> model
            is Inferred.InputRejected -> model
        }

    override fun imageEncoder(pack: ModelPack, file: File): Inferred<ImageEncoder> =
        Inferred.ModelBroken("No runner for ${Role.ImageEncoder} in this build")
}

/** SCRFD on ONNX Runtime: the core's [Scrfd] makes its input and decodes its outputs. */
internal class ScrfdDetector(override val pack: ModelPack, private val model: OnnxModel) : FaceDetector {
    private val contract = pack.model(Role.FaceDetector).contract
    private val scrfd = Scrfd(side = contract.width)

    override fun detect(image: Pixels): Inferred<List<DetectedFace>> {
        val shape = longArrayOf(1, 3, contract.height.toLong(), contract.width.toLong())
        return when (val out = model.run(contract.input, scrfd.input(image), shape, contract.outputs)) {
            is Inferred.Done -> Inferred.Done(scrfd.decode(out.value, image))
            is Inferred.ModelBroken -> out
            is Inferred.InputRejected -> out
        }
    }

    override fun close() = model.close()
}

/**
 * MobileFaceNet on ONNX Runtime: aligned chips as (v - mean) / std, channels first, all at once;
 * one vector per chip, in order, as the model gives it (not unit length).
 */
internal class MobileFaceNetEmbedder(override val pack: ModelPack, private val model: OnnxModel) : FaceEmbedder {
    private val contract = pack.model(Role.FaceEmbedder).contract

    override fun embed(chips: List<Pixels>): Inferred<List<FloatArray>> {
        if (chips.isEmpty()) return Inferred.Done(emptyList())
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
        return when (val out = model.run(contract.input, input, shape, contract.outputs)) {
            is Inferred.Done -> {
                val flat = out.value.single()
                val d = contract.dimension
                Inferred.Done(List(chips.size) { n -> flat.copyOfRange(n * d, n * d + d) })
            }

            is Inferred.ModelBroken -> {
                out
            }

            is Inferred.InputRejected -> {
                out
            }
        }
    }

    override fun close() = model.close()
}

/**
 * One model file loaded into an ONNX Runtime session: CPU, [THREADS] threads, no other
 * execution provider (XNNPACK was slower and aborted loading SCRFD on a Pixel). Failures
 * are classified here, once, as [Inferred.ModelBroken]: a file that won't load, and a run
 * that fails, as inputs are made to the contract's fixed shape and a failure is the model's
 * or the contract's, never one photo's. Use from one thread at a time; [close] frees
 * the session.
 */
class OnnxModel private constructor(private val session: OrtSession) : AutoCloseable {
    /**
     * Runs the model on [data] as float input [input] of [shape] (NCHW), giving each of
     * [outputs] flattened, in order.
     */
    fun run(input: String, data: FloatArray, shape: LongArray, outputs: List<String>): Inferred<List<FloatArray>> =
        try {
            OnnxTensor.createTensor(ENV, FloatBuffer.wrap(data), shape).use { tensor ->
                session.run(mapOf(input to tensor), outputs.toSet()).use { result ->
                    Inferred.Done(
                        outputs.map { name ->
                            val value = result.get(name).orElseThrow() as OnnxTensor
                            FloatArray(value.floatBuffer.remaining()).also { value.floatBuffer.get(it) }
                        },
                    )
                }
            }
        } catch (e: OrtException) {
            Inferred.ModelBroken("${e.code}: ${e.message}")
        }

    override fun close() = session.close()

    companion object {
        /** Threads per session: the phones' big and middle cores, measured best on both. */
        const val THREADS = 4

        // ONNX Runtime's telemetry is off: inference stays on the phone, and so does what it learns.
        private val ENV: OrtEnvironment by lazy { OrtEnvironment.getEnvironment().apply { setTelemetry(false) } }

        /** Loads [file]; [Inferred.ModelBroken] when ONNX Runtime refuses it. */
        fun open(file: File): Inferred<OnnxModel> =
            try {
                val options =
                    OrtSession.SessionOptions().apply {
                        setIntraOpNumThreads(THREADS)
                        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                    }
                Inferred.Done(OnnxModel(ENV.createSession(file.path, options)))
            } catch (e: OrtException) {
                Inferred.ModelBroken("${e.code}: ${e.message}")
            }
    }
}
