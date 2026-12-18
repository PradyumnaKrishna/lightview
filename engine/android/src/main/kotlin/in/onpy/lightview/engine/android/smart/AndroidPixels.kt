// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.smart

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import `in`.onpy.lightview.engine.android.engine
import `in`.onpy.lightview.engine.android.media.sampleSize
import `in`.onpy.lightview.engine.android.media.toPixels
import `in`.onpy.lightview.engine.models.PixelDecoder
import `in`.onpy.lightview.engine.models.Pixels
import java.io.File
import java.io.IOException
import kotlin.math.max

// Masters are stored upright, so no rotation is applied.
internal object AndroidPixels : PixelDecoder {
    override fun decode(master: File, longSide: Int): Pixels? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(master.path, bounds)
        val longest = max(bounds.outWidth, bounds.outHeight)
        if (longest <= 0) return null
        val options =
            BitmapFactory.Options().apply {
                inSampleSize = sampleSize(longest, longSide)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
        val bitmap = BitmapFactory.decodeFile(master.path, options) ?: return null
        try {
            return bitmap.toPixels()
        } finally {
            bitmap.recycle()
        }
    }
}

/**
 * Subsampled while decoding by the largest power of two keeping the long side at least [longSide], so a
 * 50 MP original never lives in memory at full size. Null when undecodable.
 */
internal fun decodeUpright(file: File, longSide: Int): Bitmap? =
    try {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSampleSize(sampleSize(max(info.size.width, info.size.height), longSide))
        }
    } catch (_: IOException) {
        null
    }
