// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import `in`.onpy.lightview.engine.preview.PreviewFiles
import `in`.onpy.lightview.engine.user.FaceBox
import `in`.onpy.lightview.engine.user.FaceKey
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Round faces' pictures: a square around a face, cut from its photo's kept preview (already
 * upright) and kept in [dir], a cache, at most [SIDE] pixels. Made once per face key; nothing
 * is downloaded, so a photo whose preview isn't kept has no crop yet.
 */
internal class FaceCrops(private val dir: File, private val files: PreviewFiles) {
    /** [face]'s crop from the preview of [contentKey], made now if needed; null when there is no preview to cut it from. */
    fun crop(face: FaceKey, contentKey: String): File? {
        val out = File(dir, "${name(face)}.jpg")
        if (out.isFile) return out
        val master = files.master(contentKey)
        if (!master.isFile) return null
        return try {
            cut(master, face)?.let { bitmap ->
                dir.mkdirs()
                val partial = File(dir, "${out.name}.part")
                try {
                    partial.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, QUALITY, it) }
                } finally {
                    bitmap.recycle()
                }
                if (partial.renameTo(out)) out else null
            }
        } catch (e: IOException) {
            EngineLog.error("face crop failed", e)
            null
        }
    }

    private fun cut(master: File, face: FaceKey): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(master.path, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) return null
        val box = face.box
        val scale = FaceBox.SCALE.toFloat()
        val cx = (box.x0 + box.x1) / 2f / scale * w
        val cy = (box.y0 + box.y1) / 2f / scale * h
        val side = max((box.x1 - box.x0) / scale * w, (box.y1 - box.y0) / scale * h) * MARGIN
        val half = min(side / 2, min(w, h) / 2f)
        val left = (cx - half).coerceIn(0f, w - 2 * half).roundToInt()
        val top = (cy - half).coerceIn(0f, h - 2 * half).roundToInt()
        val size = (2 * half).roundToInt().coerceAtLeast(1)
        val rect = Rect(left, top, min(w, left + size), min(h, top + size))
        var sample = 1
        while (rect.width() / (sample * 2) >= SIDE) sample *= 2
        val decoder = BitmapRegionDecoder.newInstance(master.path) ?: return null
        val region =
            try {
                decoder.decodeRegion(rect, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
            } finally {
                decoder.recycle()
            }
        if (region.width <= SIDE) return region
        return Bitmap
            .createScaledBitmap(
                region,
                SIDE,
                (region.height * SIDE.toFloat() / region.width).roundToInt(),
                true,
            ).also {
                if (it !== region) region.recycle()
            }
    }

    private fun name(face: FaceKey): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(face.toString().toByteArray())
            .take(16)
            .joinToString("") { "%02x".format(it) }

    private companion object {
        const val SIDE = 256
        const val QUALITY = 88
        const val MARGIN = 1.6f
    }
}
