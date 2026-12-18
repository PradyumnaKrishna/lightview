// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.media

import android.graphics.Bitmap
import `in`.onpy.lightview.engine.android.engine
import `in`.onpy.lightview.engine.models.Pixels

internal fun sampleSize(size: Int, target: Int): Int {
    var sample = 1
    while (size / (sample * 2) >= target) sample *= 2
    return sample
}

// A row at a time, so no copy of the whole bitmap is made.
internal fun Bitmap.toPixels(): Pixels {
    val row = IntArray(width)
    val rgb = ByteArray(width * height * 3)
    var i = 0
    for (y in 0 until height) {
        getPixels(row, 0, width, 0, y, width, 1)
        for (p in row) {
            rgb[i++] = (p shr 16).toByte()
            rgb[i++] = (p shr 8).toByte()
            rgb[i++] = p.toByte()
        }
    }
    return Pixels(width, height, rgb)
}
