// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import `in`.onpy.lightview.engine.ml.PixelDecoder
import `in`.onpy.lightview.engine.ml.Pixels
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

// Masters are stored upright, so no rotation is applied.
internal object AndroidPixels : PixelDecoder {
    override fun decode(master: File, longSide: Int): Pixels? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(master.path, bounds)
        val longest = max(bounds.outWidth, bounds.outHeight)
        if (longest <= 0) return null
        var sample = 1
        while (longest / (sample * 2) >= longSide) sample *= 2
        val options =
            BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
        val decoded = BitmapFactory.decodeFile(master.path, options) ?: return null
        val scale = minOf(1f, longSide.toFloat() / max(decoded.width, decoded.height))
        val bitmap =
            if (scale < 1f) {
                Bitmap
                    .createScaledBitmap(
                        decoded,
                        (decoded.width * scale).roundToInt().coerceAtLeast(1),
                        (decoded.height * scale).roundToInt().coerceAtLeast(1),
                        true,
                    ).also { if (it !== decoded) decoded.recycle() }
            } else {
                decoded
            }
        try {
            val argb = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(argb, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            val rgb = ByteArray(argb.size * 3)
            for ((i, p) in argb.withIndex()) {
                rgb[i * 3] = (p shr 16).toByte()
                rgb[i * 3 + 1] = (p shr 8).toByte()
                rgb[i * 3 + 2] = p.toByte()
            }
            return Pixels(bitmap.width, bitmap.height, rgb)
        } finally {
            bitmap.recycle()
        }
    }
}
