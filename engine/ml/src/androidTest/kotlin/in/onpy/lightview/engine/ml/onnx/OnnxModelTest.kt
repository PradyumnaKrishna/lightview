// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml.onnx

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import `in`.onpy.lightview.engine.ml.Acceleration
import `in`.onpy.lightview.engine.ml.Component
import `in`.onpy.lightview.engine.ml.Inferred
import `in`.onpy.lightview.engine.ml.Model
import `in`.onpy.lightview.engine.ml.ModelCatalog
import `in`.onpy.lightview.engine.ml.Pixels
import `in`.onpy.lightview.engine.ml.Role
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.test.assertContentEquals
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

    private object OnCpu : Acceleration {
        override fun accelerates(model: Model) = false

        override fun refused(model: Model, why: String) = Unit

        override fun closed(model: Model) = Unit
    }
}
