// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml.onnx

import android.graphics.BitmapFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import `in`.onpy.lightview.engine.ml.Align
import `in`.onpy.lightview.engine.ml.Component
import `in`.onpy.lightview.engine.ml.DetectedFace
import `in`.onpy.lightview.engine.ml.Detection
import `in`.onpy.lightview.engine.ml.Faces
import `in`.onpy.lightview.engine.ml.Inferred
import `in`.onpy.lightview.engine.ml.ModelCatalog
import `in`.onpy.lightview.engine.ml.Pixels
import `in`.onpy.lightview.engine.ml.Role
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * People's runners on the device give a desktop run's answer for one public photo: the same face, and a
 * matching vector. A desktop run pushes the photo, its answer and the pinned
 * model files to [DIR]; without them the test is skipped.
 */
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
        val runtime = OnnxRuntime()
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
                OnnxRuntime().faceEmbedder(comparer, File(DIR, "w600k_mbf.onnx")),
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
