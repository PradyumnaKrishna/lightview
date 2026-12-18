// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.phone

import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import `in`.onpy.lightview.engine.android.engine
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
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

        val jpeg = uprightTile(file, 160, 120, 60)!!
        val tile = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
        val left = tile.getPixel(tile.width / 4, tile.height / 2)

        assertTrue(Color.blue(left) > 200 && Color.red(left) < 60, "left side is #${Integer.toHexString(left)}")
    }
}
