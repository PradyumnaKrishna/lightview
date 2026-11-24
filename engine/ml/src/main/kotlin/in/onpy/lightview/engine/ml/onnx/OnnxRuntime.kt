// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml.onnx

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtSession
import `in`.onpy.lightview.engine.ml.FaceDetector
import `in`.onpy.lightview.engine.ml.FaceEmbedder
import `in`.onpy.lightview.engine.ml.ImageEncoder
import `in`.onpy.lightview.engine.ml.Inferred
import `in`.onpy.lightview.engine.ml.ModelPack
import `in`.onpy.lightview.engine.ml.ModelRuntime
import `in`.onpy.lightview.engine.ml.Role
import java.io.File
import java.nio.FloatBuffer

/**
 * The core's [ModelRuntime] on ONNX Runtime, CPU only. Each role's runner (the detector's
 * decoding, the encoders' pre-processing) arrives with the feature that needs it; until
 * then [roles] leaves it out, and the Analysis stage doesn't analyse for it.
 */
class OnnxRuntime : ModelRuntime {
    override val roles: Set<Role> = emptySet()

    override fun faceDetector(pack: ModelPack, file: File): Inferred<FaceDetector> = missing(Role.FaceDetector)

    override fun faceEmbedder(pack: ModelPack, file: File): Inferred<FaceEmbedder> = missing(Role.FaceEmbedder)

    override fun imageEncoder(pack: ModelPack, file: File): Inferred<ImageEncoder> = missing(Role.ImageEncoder)

    private fun missing(role: Role) = Inferred.ModelBroken("No runner for $role in this build")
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

        private val ENV: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }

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
