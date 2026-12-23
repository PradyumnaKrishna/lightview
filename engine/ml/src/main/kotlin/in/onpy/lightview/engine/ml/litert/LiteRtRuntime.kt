// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml.litert

import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.LiteRtException
import com.google.ai.edge.litert.TensorBuffer
import `in`.onpy.lightview.engine.models.Acceleration
import `in`.onpy.lightview.engine.models.FaceDetector
import `in`.onpy.lightview.engine.models.FaceEmbedder
import `in`.onpy.lightview.engine.models.ImageEncoder
import `in`.onpy.lightview.engine.models.Inferred
import `in`.onpy.lightview.engine.models.Model
import `in`.onpy.lightview.engine.models.ModelRuntime
import `in`.onpy.lightview.engine.models.Pixels
import `in`.onpy.lightview.engine.models.Role
import `in`.onpy.lightview.engine.models.SESSION_THREADS
import `in`.onpy.lightview.engine.models.TextEncoder
import `in`.onpy.lightview.engine.models.map
import `in`.onpy.lightview.engine.models.orElse
import java.io.File

/**
 * Runs `.tflite` image encoders and face embedders, on the GPU with a CPU fallback. When
 * [gpuCacheDir] is usable, compiled GPU programs are cached there under keys that include
 * [cacheKeySalt].
 */
class LiteRtRuntime(
    private val acceleration: Acceleration,
    private val gpuCacheDir: File? = null,
    private val cacheKeySalt: String = "",
) : ModelRuntime {
    override val roles: Set<Role> = setOf(Role.ImageEncoder, Role.FaceEmbedder)

    override fun supports(role: Role, file: File): Boolean =
        role in roles && file.extension.equals("tflite", ignoreCase = true)

    override fun faceDetector(model: Model, file: File): Inferred<FaceDetector> = elsewhere(Role.FaceDetector)

    override fun faceEmbedder(model: Model, file: File): Inferred<FaceEmbedder> =
        LiteRtModel.open(file, model, acceleration, gpuCacheDir, cacheKeySalt).map { LiteRtFaceEmbedder(model, it) }

    override fun imageEncoder(model: Model, file: File): Inferred<ImageEncoder> =
        LiteRtModel.open(file, model, acceleration, gpuCacheDir, cacheKeySalt).map { LiteRtImageEncoder(model, it) }

    override fun textEncoder(model: Model, file: File): Inferred<TextEncoder> = elsewhere(Role.TextEncoder)

    private fun elsewhere(role: Role) = Inferred.ModelBroken("LiteRT has no runner for $role")
}

/** Takes the contract's exact size. */
internal class LiteRtImageEncoder(override val model: Model, private val session: LiteRtModel) : ImageEncoder {
    private val contract = model.image
    private val input = FloatArray(3 * contract.width * contract.height)

    override fun encode(image: Pixels): Inferred<FloatArray> {
        require(image.width == contract.width && image.height == contract.height) {
            "An image must be ${contract.width}x${contract.height}"
        }
        image.planes(contract, input)
        return session.run(input)
    }

    override fun close() = session.close()
}

/** Embeds one aligned chip per run, in either layout the contract names. */
internal class LiteRtFaceEmbedder(override val model: Model, private val session: LiteRtModel) : FaceEmbedder {
    private val contract = model.image
    private val input = FloatArray(3 * contract.width * contract.height)

    override fun embed(chips: List<Pixels>): Inferred<List<FloatArray>> {
        if (chips.isEmpty()) return Inferred.Done(emptyList())
        val vectors = ArrayList<FloatArray>(chips.size)
        for (chip in chips) {
            require(chip.width == contract.width && chip.height == contract.height) {
                "A chip must be ${contract.width}x${contract.height}"
            }
            chip.planes(contract, input)
            when (val ran = session.run(input)) {
                is Inferred.Done -> vectors += ran.value
                is Inferred.Failure -> return ran
            }
        }
        return Inferred.Done(vectors)
    }

    override fun close() = session.close()
}

/** One compiled model, on the GPU or the CPU. */
internal interface Session : AutoCloseable {
    val gpu: Boolean

    fun run(input: FloatArray): FloatArray
}

/**
 * A GPU session that fails to compile, fails a run or gives values that aren't numbers (an fp16
 * overflow) is refused, and the CPU takes over for the rest of the session, running that photo again;
 * [Acceleration] decides when the GPU is given up for good. Use from one thread at a time.
 */
internal class LiteRtModel private constructor(
    private val model: Model,
    private val acceleration: Acceleration,
    private val create: (gpu: Boolean) -> Session,
    private var session: Session?,
) : AutoCloseable {
    fun run(input: FloatArray): Inferred<FloatArray> {
        // Null only once the CPU, compiled after the GPU failed, failed too.
        val now = session ?: return Inferred.ModelBroken("LiteRT could not compile ${model.name} on the CPU")
        val ran = guarded(model, acceleration, now.gpu) { now.run(input) }
        if (!now.gpu) return ran
        val why =
            when (ran) {
                is Inferred.Done -> if (ran.value.all(Float::isFinite)) return ran else NOT_FINITE
                is Inferred.Failure -> ran.detail
            }
        acceleration.refused(model, why)
        session = null
        release(model, acceleration, now)
        val cpu = ready(model, acceleration, gpu = false, create).orElse { return it }
        session = cpu
        return guarded(model, acceleration, gpu = false) { cpu.run(input) }
    }

    override fun close() {
        session?.let { release(model, acceleration, it) }
        session = null
        acceleration.closed(model)
    }

    private class Compiled(
        private val model: CompiledModel,
        private val inputs: List<TensorBuffer>,
        private val outputs: List<TensorBuffer>,
        override val gpu: Boolean,
    ) : Session {
        override fun run(input: FloatArray): FloatArray {
            inputs[0].writeFloat(input)
            model.run(inputs, outputs)
            return outputs[0].readFloat()
        }

        override fun close() {
            inputs.forEach(TensorBuffer::close)
            outputs.forEach(TensorBuffer::close)
            model.close()
        }

        companion object {
            // One per process, never closed, as ONNX Runtime's environment.
            private val environment by lazy { Environment.create() }

            fun create(file: File, options: CompiledModel.Options, gpu: Boolean): Compiled {
                val created = CompiledModel.create(file.path, options, environment)
                var inputs = emptyList<TensorBuffer>()
                try {
                    inputs = created.createInputBuffers()
                    return Compiled(created, inputs, created.createOutputBuffers(), gpu)
                } catch (e: Throwable) {
                    inputs.forEach(TensorBuffer::close)
                    created.close()
                    throw e
                }
            }
        }
    }

    companion object {
        fun open(
            file: File,
            model: Model,
            acceleration: Acceleration,
            gpuCacheDir: File? = null,
            cacheKeySalt: String = "",
        ): Inferred<LiteRtModel> =
            open(model, acceleration) { gpu ->
                val options =
                    if (gpu) {
                        CompiledModel.Options(Accelerator.GPU).apply {
                            gpuOptions = gpuOptionsFor(model, gpuCacheDir, cacheKeySalt)
                        }
                    } else {
                        CompiledModel.Options(Accelerator.CPU).apply {
                            cpuOptions = CompiledModel.CpuOptions(numThreads = SESSION_THREADS)
                        }
                    }
                Compiled.create(file, options, gpu)
            }

        internal fun open(
            model: Model,
            acceleration: Acceleration,
            create: (gpu: Boolean) -> Session,
        ): Inferred<LiteRtModel> {
            if (acceleration.accelerates(model)) {
                when (val gpu = ready(model, acceleration, gpu = true, create)) {
                    is Inferred.Done -> return Inferred.Done(LiteRtModel(model, acceleration, create, gpu.value))
                    is Inferred.Failure -> acceleration.refused(model, gpu.detail)
                }
            }
            // Only the CPU's failure is the model's.
            val cpu = ready(model, acceleration, gpu = false, create)
            if (cpu !is Inferred.Done) acceleration.closed(model)
            return cpu.map { LiteRtModel(model, acceleration, create, it) }
        }

        /**
         * Created and run once on a blank image, so a GPU that compiles the model but can't run it is
         * found at open.
         */
        private fun ready(
            model: Model,
            acceleration: Acceleration,
            gpu: Boolean,
            create: (gpu: Boolean) -> Session,
        ): Inferred<Session> {
            val session = guarded(model, acceleration, gpu) { create(gpu) }.orElse { return it }
            val contract = model.image
            val blank = FloatArray(3 * contract.width * contract.height)
            val probe = guarded(model, acceleration, gpu) { session.run(blank) }
            val wrong =
                when (probe) {
                    is Inferred.Failure -> probe.detail
                    is Inferred.Done -> wrongOutput(probe.value, contract.dimension) ?: return Inferred.Done(session)
                }
            release(model, acceleration, session)
            return Inferred.ModelBroken(wrong)
        }

        private fun release(model: Model, acceleration: Acceleration, session: Session) {
            if (session.gpu) guarded(model, acceleration, gpu = true) { session.close() } else session.close()
        }

        /**
         * On the CPU only LiteRT's own failures are the model's. On the GPU anything thrown, a missing
         * or mismatched driver library included, is a refusal: the CPU still works.
         */
        private inline fun <T> guarded(
            model: Model,
            acceleration: Acceleration,
            gpu: Boolean,
            crossinline call: () -> T,
        ): Inferred<T> {
            if (!gpu) {
                return try {
                    Inferred.Done(call())
                } catch (e: LiteRtException) {
                    Inferred.ModelBroken(e.message ?: "LiteRT failed")
                }
            }
            return try {
                Inferred.Done(acceleration.inAccelerator(model) { call() })
            } catch (e: Exception) {
                Inferred.ModelBroken("$e")
            } catch (e: LinkageError) {
                Inferred.ModelBroken("$e")
            }
        }

        private fun wrongOutput(values: FloatArray, dimension: Int): String? =
            when {
                values.size != dimension -> "${values.size} values, not $dimension"
                !values.all(Float::isFinite) -> NOT_FINITE
                else -> null
            }

        private const val NOT_FINITE = "values that aren't numbers"
    }
}

internal fun gpuOptionsFor(model: Model, gpuCacheDir: File?, cacheKeySalt: String): CompiledModel.GpuOptions {
    val precision = CompiledModel.GpuOptions.Precision.FP16
    val dir =
        gpuCacheDir?.let {
            try {
                if (it.isDirectory || it.mkdirs()) it else null
            } catch (e: Exception) {
                null
            }
        } ?: return CompiledModel.GpuOptions(precision = precision)
    return CompiledModel.GpuOptions(
        precision = precision,
        serializationDir = dir.path,
        modelCacheKey = gpuCacheKey(model, cacheKeySalt),
        serializeProgramCache = true,
    )
}

internal fun gpuCacheKey(model: Model, cacheKeySalt: String): String {
    val salt = cacheKeySalt.replace(Regex("[^A-Za-z0-9._-]"), "_")
    return if (salt.isEmpty()) model.key.value else "${model.key.value}_$salt"
}
