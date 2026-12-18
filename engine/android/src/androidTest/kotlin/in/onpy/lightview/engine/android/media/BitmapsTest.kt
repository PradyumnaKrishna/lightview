// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.media

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import `in`.onpy.lightview.engine.android.engine
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.random.Random
import kotlin.test.assertContentEquals

@RunWith(AndroidJUnit4::class)
class BitmapsTest {
    @Test
    fun rowByRowGivesTheBytesOfAWholeBitmapRead() {
        val random = Random(7)
        val (w, h) = 37 to 23
        val bitmap =
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
                for (y in 0 until h) for (x in 0 until w) setPixel(x, y, random.nextInt() or (0xff shl 24))
            }
        val argb = IntArray(w * h).also { bitmap.getPixels(it, 0, w, 0, 0, w, h) }
        val whole = ByteArray(w * h * 3)
        for ((i, p) in argb.withIndex()) {
            whole[i * 3] = (p shr 16).toByte()
            whole[i * 3 + 1] = (p shr 8).toByte()
            whole[i * 3 + 2] = p.toByte()
        }

        assertContentEquals(whole, bitmap.toPixels().rgb)
    }
}
