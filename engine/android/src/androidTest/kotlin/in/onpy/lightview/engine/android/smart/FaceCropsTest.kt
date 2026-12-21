// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.smart

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import `in`.onpy.lightview.engine.data.identity.FaceBox
import `in`.onpy.lightview.engine.data.identity.FaceKey
import `in`.onpy.lightview.engine.data.identity.Fingerprint
import `in`.onpy.lightview.engine.data.kept.PreviewFiles
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@RunWith(AndroidJUnit4::class)
class FaceCropsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = Files.createTempDirectory(context.cacheDir.toPath(), "crops").toFile()
    private val files = PreviewFiles(File(root, "masters").apply { mkdirs() }, File(root, "thumbnails"))
    private val dir = File(root, "faces")
    private val crops = FaceCrops(dir, files) { _, _ -> null }
    private val face = assertNotNull(FaceKey.parse("${"a".repeat(64)}:250,250,750,750"))
    private val other = assertNotNull(FaceKey.parse("${"b".repeat(64)}:250,250,750,750"))

    @Test
    fun aCropFollowsAPreviewMadeAgain() {
        master(Color.RED, modified = 1_000_000)
        crops.crop(face, CONTENT, phoneId = null)

        master(Color.BLUE, modified = 2_000_000)
        val crop = assertNotNull(crops.crop(face, CONTENT, phoneId = null))

        val pixel = BitmapFactory.decodeFile(crop.path).run { getPixel(width / 2, height / 2) }
        assertTrue(Color.blue(pixel) > 200 && Color.red(pixel) < 50, "not blue: ${Integer.toHexString(pixel)}")
    }

    @Test
    fun pruningKeepsOnlyTheNewestCropOfFacesStillFound() {
        master(Color.RED, modified = 1_000_000)
        crops.crop(face, CONTENT, phoneId = null)
        crops.crop(other, CONTENT, phoneId = null)
        master(Color.BLUE, modified = 2_000_000)
        val newest = assertNotNull(crops.crop(face, CONTENT, phoneId = null))

        crops.prune(listOf(face.toString()))

        assertEquals(listOf(newest.name), dir.list()?.toList())
    }

    @Test
    fun aPhonePhotosCropStaysOnceThePhotoIsGone() {
        val fromPhone =
            FaceCrops(dir, files) { _, side -> Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888) }
        val made = assertNotNull(fromPhone.crop(face, CONTENT, phoneId = 1))

        assertEquals(made, crops.cached(face, CONTENT))
    }

    @Test
    fun aFaceFillingA256PxPhonePhotoGetsACrop() {
        val fromPhone = FaceCrops(dir, files) { _, _ -> gradient(256, 256) }
        val whole = faceAt(assertNotNull(FaceBox.parse("0,0,1000,1000")))

        assertNotNull(fromPhone.crop(whole, "phone", phoneId = 1))
    }

    @Test
    fun aCropIsTheFacesSquareMovedInsideThePhoto() {
        for ((w, h) in listOf(600 to 300, 300 to 600)) {
            val master = gradient(w, h)
            files.master("$w").outputStream().use { master.compress(Bitmap.CompressFormat.PNG, 100, it) }
            BOXES.forEach { assertCut(crops.crop(faceAt(it), "$w", phoneId = null), it, w to h, side = null) }
        }
        var whole = 0 to 0
        val fromPhone = FaceCrops(dir, files) { _, side -> gradient(side, side / 2).also { whole = side to side / 2 } }
        BOXES.forEach { assertCut(fromPhone.crop(faceAt(it), "phone", phoneId = 1), it, whole, side = 256) }
    }

    // The square is 1.6 times the box's longer side, at most the photo's short side, centred on the box and moved
    // inside the photo. Red counts x and green y, so a crop's corners tell where it was cut.
    private fun assertCut(crop: File?, box: FaceBox, photo: Pair<Int, Int>, side: Int?) {
        val (w, h) = photo
        val bitmap = BitmapFactory.decodeFile(assertNotNull(crop).path)
        val square = min(max((box.x1 - box.x0) * w, (box.y1 - box.y0) * h) * 1.6 / 1000, min(w, h).toDouble())
        val left = ((box.x0 + box.x1) / 2000.0 * w - square / 2).coerceIn(0.0, w - square)
        val top = ((box.y0 + box.y1) / 2000.0 * h - square / 2).coerceIn(0.0, h - square)
        val size = side ?: min(square.roundToInt(), 256)
        assertTrue(
            abs(bitmap.width - size) <= 1 && abs(bitmap.height - size) <= 1,
            "$box: ${bitmap.width}x${bitmap.height}",
        )
        assertAt(bitmap.getPixel(0, 0), left / (w - 1), top / (h - 1), box)
        val end = bitmap.getPixel(bitmap.width - 1, bitmap.height - 1)
        assertAt(end, (left + square - 1) / (w - 1), (top + square - 1) / (h - 1), box)
    }

    private fun assertAt(pixel: Int, x: Double, y: Double, box: FaceBox) {
        val off = max(abs(Color.red(pixel) - x * 255), abs(Color.green(pixel) - y * 255))
        assertTrue(off <= TOLERANCE, "$box: ${Integer.toHexString(pixel)} against x $x, y $y")
    }

    private fun gradient(w: Int, h: Int): Bitmap {
        val colours = IntArray(w * h) { Color.rgb(it % w * 255 / (w - 1), it / w * 255 / (h - 1), 0) }
        return Bitmap.createBitmap(colours, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun faceAt(box: FaceBox) = FaceKey(Fingerprint("c".repeat(64)), box)

    private fun master(colour: Int, modified: Long) {
        val file = files.master(CONTENT)
        val bitmap = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888).apply { eraseColor(colour) }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        file.setLastModified(modified)
    }

    private companion object {
        const val CONTENT = "content"

        // JPEG and scaling move a corner's colour a few units; six is 2.4% of the photo's side.
        const val TOLERANCE = 6

        val BOXES =
            listOf(
                "400,400,600,600",
                "0,400,100,600",
                "900,400,1000,600",
                "400,0,600,100",
                "400,900,600,1000",
                "0,0,1000,1000",
            ).map { assertNotNull(FaceBox.parse(it)) }
    }
}
