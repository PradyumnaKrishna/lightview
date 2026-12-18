// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml.onnx

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import `in`.onpy.lightview.engine.models.Acceleration
import `in`.onpy.lightview.engine.models.Component
import `in`.onpy.lightview.engine.models.Inferred
import `in`.onpy.lightview.engine.models.Model
import `in`.onpy.lightview.engine.models.ModelCatalog
import `in`.onpy.lightview.engine.models.Pixels
import `in`.onpy.lightview.engine.models.Role
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs

@RunWith(AndroidJUnit4::class)
class OnnxModelTest {
    private val context = InstrumentationRegistry.getInstrumentation().context
    private val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
    private val embedder = ModelCatalog.RELEASE.packFor(Component.People).model(Role.FaceEmbedder)

    private fun asset(name: String): File =
        File(dir, name).also { file ->
            context.assets.open(name).use { input -> file.outputStream().use(input::copyTo) }
        }

    @Test
    fun runsAModelOnTheCpu() {
        val model = assertIs<Inferred.Done<OnnxModel>>(OnnxModel.open(asset("double.onnx"), embedder, OnCpu)).value

        val out = model.use { it.outputs("x", floatArrayOf(1f, 2f, 3f), longArrayOf(1, 3), listOf("y")) }

        assertContentEquals(floatArrayOf(2f, 4f, 6f), out.single())
    }

    @Test
    fun aFileThatIsNoModelIsBroken() {
        val junk = File(dir, "junk.onnx").apply { writeText("not a model") }

        assertIs<Inferred.ModelBroken>(OnnxModel.open(junk, embedder, OnCpu))
    }

    @Test
    fun aModelNotMatchingItsContractIsBrokenInsteadOfThrowing() {
        val model = assertIs<Inferred.Done<OnnxModel>>(OnnxModel.open(asset("double.onnx"), embedder, OnCpu)).value
        val arcFace = ArcFaceEmbedder(embedder, model)
        val side = embedder.image.width

        val out = arcFace.use { it.embed(listOf(Pixels(side, side, ByteArray(side * side * 3)))) }

        assertIs<Inferred.ModelBroken>(out)
    }

    @Test
    fun sessionsNeverSpinWhereverTheProcessRuns() {
        val spinning =
            listOf(false, true).map { xnnpack ->
                OnnxModel.options(xnnpack).use { it.configEntries["session.intra_op.allow_spinning"] }
            }

        assertEquals(listOf("0", "0"), spinning)
    }

    private object OnCpu : Acceleration {
        override fun accelerates(model: Model) = false

        override fun refused(model: Model, why: String) = Unit

        override fun closed(model: Model) = Unit
    }
}
