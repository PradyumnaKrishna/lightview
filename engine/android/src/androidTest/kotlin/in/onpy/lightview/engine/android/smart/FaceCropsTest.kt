// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.smart

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import `in`.onpy.lightview.engine.data.identity.FaceKey
import `in`.onpy.lightview.engine.data.kept.PreviewFiles
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files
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

    private fun master(colour: Int, modified: Long) {
        val file = files.master(CONTENT)
        val bitmap = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888).apply { eraseColor(colour) }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        file.setLastModified(modified)
    }

    private companion object {
        const val CONTENT = "content"
    }
}
