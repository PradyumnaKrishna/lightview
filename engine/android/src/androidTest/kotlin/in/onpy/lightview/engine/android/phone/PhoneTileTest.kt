// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.phone

import android.content.ContentUris
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(AndroidJUnit4::class)
class PhoneTileTest {
    // Stored with its left half red and its right half blue, shown mirrored by EXIF orientation 2, with an
    // embedded thumbnail that Android's own thumbnail would use unmirrored:
    //   magick -size 80x120 xc:red -size 80x120 xc:blue +append -quality 95 mirrored.jpg
    //   magick mirrored.jpg -resize 40x30 thumb.jpg
    //   exiftool -Orientation#=2 "-ThumbnailImage<=thumb.jpg" mirrored.jpg
    @Test
    fun aMirroredPhotosTileShowsItMirrored() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val file = File(instrumentation.targetContext.cacheDir, "mirrored.jpg")
        instrumentation.context.assets.open("mirrored.jpg").use { input ->
            file.outputStream().use { input.copyTo(it) }
        }

        val jpeg = uprightTile(ImageDecoder.createSource(file), 160, 120, 60)!!
        val tile = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
        val left = tile.getPixel(tile.width / 4, tile.height / 2)

        assertTrue(Color.blue(left) > 200 && Color.red(left) < 60, "left side is #${Integer.toHexString(left)}")
    }

    @Test
    fun aPageLongScreenshotsTileIsSharpAndShowsItsMiddle() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val page = Bitmap.createBitmap(1080, 10_000, Bitmap.Config.ARGB_8888)
        Canvas(page).apply {
            drawColor(Color.WHITE)
            drawRect(0f, 4_900f, 1080f, 5_100f, Paint().apply { color = Color.RED })
        }
        val name = ContentValues().apply { put(MediaStore.Images.Media.DISPLAY_NAME, "page-long.png") }
        val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, name)!!
        try {
            context.contentResolver.openOutputStream(uri)!!.use { page.compress(Bitmap.CompressFormat.PNG, 100, it) }

            val jpeg = PhoneMediaStore(context).thumbnail(ContentUris.parseId(uri), 320, null, frontCamera = false)!!
            val tile = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)

            assertEquals(320 to 960, tile.width to tile.height)
            val middle = tile.getPixel(160, 480)
            assertTrue(Color.red(middle) > 200 && Color.green(middle) < 60, "middle is #${Integer.toHexString(middle)}")
        } finally {
            context.contentResolver.delete(uri, null, null)
        }
    }
}
