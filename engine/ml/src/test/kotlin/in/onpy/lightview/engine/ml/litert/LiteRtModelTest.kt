// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml.litert

import com.google.ai.edge.litert.CompiledModel
import `in`.onpy.lightview.engine.models.Acceleration
import `in`.onpy.lightview.engine.models.Inferred
import `in`.onpy.lightview.engine.models.Model
import `in`.onpy.lightview.engine.models.ModelPack
import `in`.onpy.lightview.engine.models.Role
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LiteRtModelTest {
    private val model =
        Model(
            Role.ImageEncoder,
            "image",
            "image.tflite",
            "0".repeat(64),
            1,
            ModelPack.Contract.Image("in", 2, 2, 127.5f, 127.5f, listOf("out"), 4),
        )

    private val refused = mutableListOf<String>()
    private var closed = 0

    private val acceleration =
        object : Acceleration {
            override fun accelerates(model: Model) = true

            override fun refused(model: Model, why: String) {
                refused += why
            }

            override fun closed(model: Model) {
                closed++
            }
        }

    private val gpuCreated = mutableListOf<Boolean>()

    private class Fake(override val gpu: Boolean, val output: (FloatArray) -> FloatArray) : Session {
        override fun run(input: FloatArray) = output(input)

        override fun close() {}
    }

    private var cpu: () -> Session = { Fake(gpu = false) { FloatArray(4) { 0.5f } } }

    private fun open(gpu: () -> Session) =
        LiteRtModel.open(model, acceleration) { onGpu ->
            gpuCreated += onGpu
            if (onGpu) gpu() else cpu()
        }

    @Test
    fun `a photo the GPU gives values that aren't numbers for runs again on the CPU`() {
        // The blank image the open runs passes; a photo overflows.
        val opened =
            open { Fake(gpu = true) { input -> FloatArray(4) { if (input.any { it != 0f }) Float.NaN else 0f } } }
        val session = assertIs<Inferred.Done<LiteRtModel>>(opened).value

        assertEquals(listOf(0.5f, 0.5f, 0.5f, 0.5f), session.run(FloatArray(12) { 1f }).values())
        session.run(FloatArray(12) { 1f })

        assertEquals(listOf("values that aren't numbers"), refused)
        assertEquals(listOf(true, false), gpuCreated)
    }

    @Test
    fun `a GPU whose accelerator library won't load leaves the model on the CPU`() {
        val opened = open { throw UnsatisfiedLinkError("libLiteRtClGlAccelerator.so") }

        val session = assertIs<Inferred.Done<LiteRtModel>>(opened).value
        assertEquals(listOf(0.5f, 0.5f, 0.5f, 0.5f), session.run(FloatArray(12)).values())
        assertEquals(1, refused.size)
    }

    @Test
    fun `only the CPU's failure is the model's`() {
        cpu = { Fake(gpu = false) { FloatArray(2) } }

        val opened = open { throw UnsatisfiedLinkError("libLiteRtClGlAccelerator.so") }

        assertIs<Inferred.ModelBroken>(opened)
        assertEquals("2 values, not 4", opened.detail)
        assertEquals(1, closed)
    }

    @Test
    fun `GPU options cache the compiled program under the model and build key`(
        @TempDir root: File,
    ) {
        val dir = File(root, "litert-gpu")

        val first = gpuOptionsFor(model, dir, "build-1")
        val second = gpuOptionsFor(model, dir, "build-2")

        assertTrue(dir.isDirectory)
        assertEquals(CompiledModel.GpuOptions.Precision.FP16, first.precision)
        assertEquals(dir.path, first.serializationDir)
        assertEquals(true, first.serializeProgramCache)
        assertTrue(first.modelCacheKey?.contains(model.key.value) == true)
        assertNotEquals(first.modelCacheKey, second.modelCacheKey)
    }

    @Test
    fun `GPU options leave the cache off when the directory cannot be created`(
        @TempDir root: File,
    ) {
        val blocker = File(root, "litert-gpu").apply { writeText("not a directory") }

        val blocked = gpuOptionsFor(model, blocker, "build")
        val disabled = gpuOptionsFor(model, null, "build")

        for (options in listOf(blocked, disabled)) {
            assertEquals(CompiledModel.GpuOptions.Precision.FP16, options.precision)
            assertNull(options.serializationDir)
            assertNull(options.modelCacheKey)
        }
    }

    private fun Inferred<FloatArray>.values() = assertIs<Inferred.Done<FloatArray>>(this).value.toList()
}
