// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml.onnx

import android.graphics.BitmapFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import `in`.onpy.lightview.engine.ml.Align
import `in`.onpy.lightview.engine.ml.Component
import `in`.onpy.lightview.engine.ml.DetectedFace
import `in`.onpy.lightview.engine.ml.Faces
import `in`.onpy.lightview.engine.ml.Inferred
import `in`.onpy.lightview.engine.ml.ModelCatalog
import `in`.onpy.lightview.engine.ml.Pixels
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * People's runners on the device give a desktop run's answer for one public photo: the same face, and a
 * matching vector. tools/ml/faces/golden.py pushes the photo, the desktop run's answer and the pinned
 * model files to [DIR]; without them the test is skipped.
 */
@RunWith(AndroidJUnit4::class)
class PeopleRunnersTest {
    private val pack = ModelCatalog.RELEASE.packFor(Component.People)

    @Test
    fun findsAndMatchesAFaceAsTheMacDoes() {
        val golden = File(DIR, "golden.json")
        assumeTrue("Run tools/ml/faces/golden.py first", golden.isFile)
        val expected = JSONObject(golden.readText())
        val image = decode(File(DIR, "face.jpg"))
        val runtime = OnnxRuntime()
        val detector =
            assertIs<Inferred.Done<*>>(
                runtime.faceDetector(pack, File(DIR, "det_500m.onnx")),
            ).value as ScrfdDetector
        val embedder =
            assertIs<Inferred.Done<*>>(
                runtime.faceEmbedder(pack, File(DIR, "w600k_mbf.onnx")),
            ).value as MobileFaceNetEmbedder

        val face = assertIs<Inferred.Done<List<DetectedFace>>>(detector.use { it.detect(image) }).value.first()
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
        // The runner gives the model's raw vector; the reference one is unit length.
        val norm = kotlin.math.sqrt(vector.sumOf { it.toDouble() * it })
        val cosine = (0 until mac.length()).sumOf { vector[it] * mac.getDouble(it) } / norm
        assertTrue(cosine >= 0.99, "cosine with the Mac's vector $cosine")
    }

    @Test
    fun aFaceMatchedAmongOthersGivesTheVectorItGetsAlone() {
        assumeTrue("Run tools/ml/faces/golden.py first", File(DIR, "face.jpg").isFile)
        val image = decode(File(DIR, "face.jpg"))
        val embedder =
            assertIs<Inferred.Done<*>>(
                OnnxRuntime().faceEmbedder(pack, File(DIR, "w600k_mbf.onnx")),
            ).value as MobileFaceNetEmbedder
        // Chips cut from two places of the photo: what matters is that the batch keeps them apart.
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

        val cosine = alone.indices.sumOf { (alone[it] * together[it]).toDouble() }
        assertTrue(cosine > 0.9999, "cosine $cosine")
    }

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
