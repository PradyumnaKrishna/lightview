// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml.onnx

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import android.graphics.BitmapFactory
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import `in`.onpy.lightview.engine.ml.Acceleration
import `in`.onpy.lightview.engine.ml.Align
import `in`.onpy.lightview.engine.ml.Component
import `in`.onpy.lightview.engine.ml.DetectedFace
import `in`.onpy.lightview.engine.ml.Detection
import `in`.onpy.lightview.engine.ml.Faces
import `in`.onpy.lightview.engine.ml.Inferred
import `in`.onpy.lightview.engine.ml.Model
import `in`.onpy.lightview.engine.ml.ModelCatalog
import `in`.onpy.lightview.engine.ml.Pixels
import `in`.onpy.lightview.engine.ml.Role
import `in`.onpy.lightview.engine.ml.Threading
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Skipped unless the photo, a desktop reference answer and the model files were pushed to [DIR]. */
@RunWith(AndroidJUnit4::class)
class PeopleRunnersTest {
    private val pack = ModelCatalog.RELEASE.packFor(Component.People)
    private val finder = pack.model(Role.FaceDetector)
    private val comparer = pack.model(Role.FaceEmbedder)

    @Test
    fun findsAndMatchesAFaceAsTheMacDoes() {
        val golden = File(DIR, "golden.json")
        assumeTrue("Run golden.py from the lab branch first", golden.isFile)
        val expected = JSONObject(golden.readText())
        val image = decode(File(DIR, "face.jpg"))
        val runtime = OnnxRuntime(OnCpu)
        val detector =
            assertIs<Inferred.Done<*>>(
                runtime.faceDetector(finder, File(DIR, "det_500m.onnx")),
            ).value as ScrfdDetector
        val embedder =
            assertIs<Inferred.Done<*>>(
                runtime.faceEmbedder(comparer, File(DIR, "w600k_mbf.onnx")),
            ).value as ArcFaceEmbedder

        val face = assertIs<Inferred.Done<Detection>>(detector.use { it.detect(image) }).value.faces.first()
        val chip = Align.chip(image, Align.pointsIn(image, face), Faces.ARCFACE_112, 112)
        val vector = assertIs<Inferred.Done<List<FloatArray>>>(embedder.use { it.embed(listOf(chip)) }).value.single()

        val box = expected.getJSONArray("box")
        val found =
            listOf(
                face.left * image.width,
                face.top * image.height,
                face.right * image.width,
                face.bottom * image.height,
            )
        for (i in 0 until 4) assertTrue(abs(found[i] - box.getDouble(i)) <= 2, "box $found against $box")
        val mac = expected.getJSONArray("vector")
        // The runner gives the model's raw vector; the reference is unit length.
        val norm = sqrt(vector.sumOf { it.toDouble() * it })
        val cosine = (0 until mac.length()).sumOf { vector[it] * mac.getDouble(it) } / norm
        assertTrue(cosine >= 0.99, "cosine with the Mac's vector $cosine")
    }

    @Test
    fun aFaceMatchedAmongOthersGivesTheVectorItGetsAlone() {
        assumeTrue("Run golden.py from the lab branch first", File(DIR, "face.jpg").isFile)
        val image = decode(File(DIR, "face.jpg"))
        val embedder =
            assertIs<Inferred.Done<*>>(
                OnnxRuntime(OnCpu).faceEmbedder(comparer, File(DIR, "w600k_mbf.onnx")),
            ).value as ArcFaceEmbedder
        val chip = Align.chip(image, Faces.ARCFACE_112, Faces.ARCFACE_112, 112)
        val other =
            Align.chip(
                image,
                Faces.ARCFACE_112.map {
                    DetectedFace.Point(it.x + 40, it.y + 30)
                },
                Faces.ARCFACE_112,
                112,
            )

        val (alone, together) =
            embedder.use {
                val alone = assertIs<Inferred.Done<List<FloatArray>>>(it.embed(listOf(chip))).value.single()
                alone to assertIs<Inferred.Done<List<FloatArray>>>(it.embed(listOf(other, chip, other))).value[1]
            }

        // Raw vectors, not unit length: their dot product alone would pass at any angle.
        val cosine = dot(alone, together) / sqrt(dot(alone, alone) * dot(together, together))
        assertTrue(cosine > 0.9999, "cosine $cosine")
    }

    @Test
    fun r50GivesUnderXnnpackTheVectorsItGivesOnTheCpu() {
        val file = File(DIR, "w600k_r50.onnx")
        assumeTrue("Push w600k_r50.onnx to $DIR first", file.isFile && File(DIR, "face.jpg").isFile)
        val r50 =
            ModelCatalog.RELEASE.packs
                .flatMap { it.models }
                .single { it.name == "arcface-r50" }
        val image = decode(File(DIR, "face.jpg"))
        val chips =
            listOf(
                Align.chip(image, Faces.ARCFACE_112, Faces.ARCFACE_112, 112),
                Align.chip(
                    image,
                    Faces.ARCFACE_112.map { DetectedFace.Point(it.x + 40, it.y + 30) },
                    Faces.ARCFACE_112,
                    112,
                ),
            )
        val heard = mutableListOf<String>()
        val xnnpack =
            object : Acceleration {
                override fun accelerates(model: Model) = true

                override fun refused(model: Model, why: String) {
                    heard += "refused: $why"
                }

                override fun closed(model: Model) {
                    heard += "closed"
                }
            }

        fun vectors(runtime: OnnxRuntime) =
            assertIs<Inferred.Done<*>>(runtime.faceEmbedder(r50, file)).value.let { embedder ->
                (embedder as ArcFaceEmbedder).use { assertIs<Inferred.Done<List<FloatArray>>>(it.embed(chips)).value }
            }
        val cpu = vectors(OnnxRuntime(OnCpu))
        val accelerated = vectors(OnnxRuntime(xnnpack))

        assertEquals(listOf("closed"), heard)
        for ((a, b) in cpu.zip(accelerated)) {
            val cosine = dot(a, b) / sqrt(dot(a, a) * dot(b, b))
            Log.i("PeopleRunnersTest", "r50 XNNPACK against CPU: cosine $cosine")
            assertTrue(cosine >= 0.9999, "cosine $cosine")
        }
    }

    @Test
    fun r50RunsNodesOnXnnpack() {
        val file = File(DIR, "w600k_r50.onnx")
        assumeTrue("Push w600k_r50.onnx to $DIR first", file.isFile)
        val contract =
            ModelCatalog.RELEASE.packs
                .flatMap { it.models }
                .single { it.name == "arcface-r50" }
                .image
        val profiles = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val env = OrtEnvironment.getEnvironment()
        val options = OnnxModel.options(xnnpack = true, Threading.Default)
        options.enableProfiling(File(profiles, "r50").path)
        val profile =
            env.createSession(file.path, options).use { session ->
                val shape = longArrayOf(1, 3, contract.height.toLong(), contract.width.toLong())
                OnnxTensor.createTensor(env, FloatBuffer.allocate(3 * contract.height * contract.width), shape).use {
                    session.run(mapOf(contract.input to it)).close()
                }
                File(session.endProfiling())
            }

        val nodes =
            JSONArray(profile.readText()).let { events ->
                (0 until events.length()).mapNotNull {
                    events
                        .getJSONObject(it)
                        .optJSONObject("args")
                        ?.optString("provider")
                        ?.ifEmpty { null }
                }
            }
        profile.delete()
        Log.i("PeopleRunnersTest", "r50 nodes by provider: ${nodes.groupingBy { it }.eachCount()}")
        assertTrue("XnnpackExecutionProvider" in nodes, "providers ${nodes.toSet()}")
    }

    private object OnCpu : Acceleration {
        override fun accelerates(model: Model) = false

        override fun refused(model: Model, why: String) = Unit

        override fun closed(model: Model) = Unit
    }

    private fun dot(a: FloatArray, b: FloatArray) = a.indices.sumOf { a[it].toDouble() * b[it] }

    private fun decode(file: File): Pixels {
        val bitmap = BitmapFactory.decodeFile(file.path)
        val argb = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(argb, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val rgb = ByteArray(argb.size * 3)
        for ((i, p) in argb.withIndex()) {
            rgb[i * 3] = (p shr 16).toByte()
            rgb[i * 3 + 1] = (p shr 8).toByte()
            rgb[i * 3 + 2] = p.toByte()
        }
        return Pixels(bitmap.width, bitmap.height, rgb)
    }

    private companion object {
        val DIR = File("/data/local/tmp/lightview-ml")
    }
}
