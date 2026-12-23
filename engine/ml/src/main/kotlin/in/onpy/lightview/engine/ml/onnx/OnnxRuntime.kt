// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml.onnx

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtSession
import `in`.onpy.lightview.engine.models.Boxes15
import `in`.onpy.lightview.engine.models.Detection
import `in`.onpy.lightview.engine.models.FaceDetector
import `in`.onpy.lightview.engine.models.FaceEmbedder
import `in`.onpy.lightview.engine.models.ImageEncoder
import `in`.onpy.lightview.engine.models.Inferred
import `in`.onpy.lightview.engine.models.Letterbox
import `in`.onpy.lightview.engine.models.Model
import `in`.onpy.lightview.engine.models.ModelPack
import `in`.onpy.lightview.engine.models.ModelRuntime
import `in`.onpy.lightview.engine.models.Pixels
import `in`.onpy.lightview.engine.models.Role
import `in`.onpy.lightview.engine.models.SESSION_THREADS
import `in`.onpy.lightview.engine.models.TextEncoder
import `in`.onpy.lightview.engine.models.map
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer

/** Runs `.onnx` models for every image and text role, on the CPU. */
class OnnxRuntime : ModelRuntime {
    override val roles: Set<Role> =
        setOf(Role.FaceDetector, Role.FaceEmbedder, Role.ImageEncoder, Role.TextEncoder)

    override fun supports(role: Role, file: File): Boolean =
        role in roles && file.extension.equals("onnx", ignoreCase = true)

    override fun faceDetector(model: Model, file: File): Inferred<FaceDetector> =
        OnnxModel.open(file).map { OnnxFaceDetector(model, it) }

    override fun faceEmbedder(model: Model, file: File): Inferred<FaceEmbedder> =
        OnnxModel.open(file).map { OnnxFaceEmbedder(model, it) }

    override fun imageEncoder(model: Model, file: File): Inferred<ImageEncoder> =
        OnnxModel.open(file).map { OnnxImageEncoder(model, it) }

    override fun textEncoder(model: Model, file: File): Inferred<TextEncoder> =
        OnnxModel.open(file).map { OnnxTextEncoder(model, it) }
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

internal class OnnxFaceDetector(override val model: Model, private val session: OnnxModel) : FaceDetector {
    private val contract = model.image
    private val input = FloatArray(3 * contract.width * contract.height)

    override fun detect(image: Pixels): Inferred<Detection> =
        broken {
            image.planes(contract, input)
            val output = session.outputs(contract.input, input, contract.shape(), contract.outputs).single()
            // The input image is packed at the top-left of the contract canvas at 1:1.
            Boxes15.decode(output, Letterbox(image.width, image.height))
        }

    override fun close() = session.close()
}

// Vectors come out as the model gives them, not unit length.
internal class OnnxFaceEmbedder(override val model: Model, private val session: OnnxModel) : FaceEmbedder {
    private val contract = model.image

    override fun embed(chips: List<Pixels>): Inferred<List<FloatArray>> =
        broken {
            if (chips.isEmpty()) return@broken emptyList()
            val side = contract.width
            val plane = side * side
            val input = FloatArray(chips.size * 3 * plane)
            for ((n, chip) in chips.withIndex()) {
                require(chip.width == side && chip.height == side) { "A chip must be $side px" }
                chip.planes(contract, input, at = n * 3 * plane)
            }
            val flat =
                session
                    .outputs(
                        contract.input,
                        input,
                        contract.shape(chips.size.toLong()),
                        contract.outputs,
                    ).single()
            val dimension = contract.dimension
            if (flat.size != chips.size * dimension) {
                throw BadOutput("${flat.size} values for ${chips.size} chips of $dimension")
            }
            List(chips.size) { n -> flat.copyOfRange(n * dimension, n * dimension + dimension) }
        }

    override fun close() = session.close()
}

/** A model whose output doesn't match its contract is broken, not a photo's fault. */
internal class BadOutput(detail: String) : RuntimeException(detail)

internal class OnnxImageEncoder(override val model: Model, private val session: OnnxModel) : ImageEncoder {
    private val contract = model.image
    private val input = FloatArray(3 * contract.width * contract.height)

    override fun encode(image: Pixels): Inferred<FloatArray> {
        require(image.width == contract.width && image.height == contract.height) {
            "An image must be ${contract.width}x${contract.height}"
        }
        image.planes(contract, input)
        return broken {
            val values = session.outputs(contract.input, input, contract.shape(), contract.outputs).single()
            if (values.size != contract.dimension) {
                throw BadOutput("${values.size} values, not ${contract.dimension}")
            }
            values
        }
    }

    override fun close() = session.close()
}

private fun ModelPack.Contract.Image.shape(batch: Long = 1): LongArray =
    when (layout) {
        ModelPack.Contract.Layout.Nchw -> longArrayOf(batch, 3, height.toLong(), width.toLong())
        ModelPack.Contract.Layout.Nhwc -> longArrayOf(batch, height.toLong(), width.toLong(), 3)
    }

/** Use from one thread at a time. */
class OnnxModel private constructor(private val session: OrtSession) : AutoCloseable {
    internal fun outputs(input: String, data: FloatArray, shape: LongArray, outputs: List<String>): List<FloatArray> =
        infer(input, outputs) { OnnxTensor.createTensor(ENV, direct(data), shape) }

    // A few token IDs: ONNX Runtime's copy of a heap buffer costs nothing.
    internal fun outputs(input: String, ids: LongArray, shape: LongArray, outputs: List<String>): List<FloatArray> =
        infer(input, outputs) { OnnxTensor.createTensor(ENV, LongBuffer.wrap(ids), shape) }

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
            session.run(mapOf(input to tensor), outputs.toSet()).use { result ->
                // floatBuffer copies the output into a new heap buffer on each call: read it once.
                outputs.map { name -> (result.get(name).orElseThrow() as OnnxTensor).floatBuffer.array() }
            }
        }

    override fun close() {
        session.close()
        held = null
    }

    companion object {
        // ONNX Runtime's telemetry is off: inference stays on the phone, and so does what it learns.
        private val ENV: OrtEnvironment by lazy { OrtEnvironment.getEnvironment().apply { setTelemetry(false) } }

        internal fun open(file: File): Inferred<OnnxModel> =
            broken { OnnxModel(options().use { ENV.createSession(file.path, it) }) }

        internal fun options() =
            OrtSession.SessionOptions().apply {
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                addConfigEntry("session.intra_op.allow_spinning", "0")
                setIntraOpNumThreads(SESSION_THREADS)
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
    } catch (e: BadOutput) {
        Inferred.ModelBroken(e.message ?: "bad output")
    }
