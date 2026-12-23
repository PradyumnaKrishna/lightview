// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml.onnx

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import `in`.onpy.lightview.engine.models.Inferred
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
    private val embedder = ModelCatalog.RELEASE.model(Role.FaceEmbedder)

    private fun asset(name: String): File =
        File(dir, name).also { file ->
            context.assets.open(name).use { input -> file.outputStream().use(input::copyTo) }
        }

    @Test
    fun runsAModelOnTheCpu() {
        val model = assertIs<Inferred.Done<OnnxModel>>(OnnxModel.open(asset("double.onnx"))).value

        val out = model.use { it.outputs("x", floatArrayOf(1f, 2f, 3f), longArrayOf(1, 3), listOf("y")) }

        assertContentEquals(floatArrayOf(2f, 4f, 6f), out.single())
    }

    @Test
    fun aFileThatIsNoModelIsBroken() {
        val junk = File(dir, "junk.onnx").apply { writeText("not a model") }

        assertIs<Inferred.ModelBroken>(OnnxModel.open(junk))
    }

    @Test
    fun aModelNotMatchingItsContractIsBrokenInsteadOfThrowing() {
        val model = assertIs<Inferred.Done<OnnxModel>>(OnnxModel.open(asset("double.onnx"))).value
        val faceEmbedder = OnnxFaceEmbedder(embedder, model)
        val side = embedder.image.width

        val out = faceEmbedder.use { it.embed(listOf(Pixels(side, side, ByteArray(side * side * 3)))) }

        assertIs<Inferred.ModelBroken>(out)
    }

    @Test
    fun sessionsNeverSpinWhereverTheProcessRuns() {
        val spinning = OnnxModel.options().use { it.configEntries["session.intra_op.allow_spinning"] }

        assertEquals("0", spinning)
    }
}
