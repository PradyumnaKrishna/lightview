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

// Made once per face key and preview, so a preview made again gets new crops.
internal class FaceCrops(private val dir: File, private val files: PreviewFiles) {
    /** [face]'s crop from the preview of [contentKey], made now if needed; null when there is no preview to cut it from. */
    fun crop(face: FaceKey, contentKey: String): File? {
        val master = files.master(contentKey)
        if (!master.isFile) return null
        val out =
            File(
                dir,
                "${name(face.toString())}-${master.lastModified().toString(36)}-${master.length().toString(36)}.jpg",
            )
        if (out.isFile) return out
        return try {
            cut(master, face)?.let { bitmap ->
                dir.mkdirs()
                // A name of its own, so two requests for one crop never write the same file.
                val partial = File.createTempFile("crop", PART, dir)
                try {
                    partial.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, QUALITY, it) }
                    if (partial.renameTo(out)) out else null
                } finally {
                    bitmap.recycle()
                    partial.delete()
                }
            }
        } catch (e: IOException) {
            EngineLog.error("face crop failed", e)
            null
        }
    }

    // Older crops of a face were cut from a replaced preview.
    fun prune(faces: () -> Collection<String>) {
        val all = dir.listFiles()?.takeIf { it.isNotEmpty() } ?: return
        val (crops, partial) = all.partition { it.name.endsWith(".jpg") }
        val stale = System.currentTimeMillis() - PART_AGE_MS
        partial.filter { it.lastModified() < stale }.forEach(File::delete)
        val live = faces().mapTo(HashSet()) { name(it) }
        crops.groupBy { it.name.substringBefore('-') }.forEach { (face, its) ->
            val kept = if (face in live) its.maxBy(::masterTime) else null
            its.filter { it !== kept }.forEach(File::delete)
        }
    }

    private fun masterTime(crop: File): Long =
        crop.name
            .split('-')
            .getOrNull(1)
            ?.toLongOrNull(36) ?: 0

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
        val sample = sampleSize(rect.width(), SIDE)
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

    private fun name(face: String): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(face.toByteArray())
            .take(16)
            .joinToString("") { "%02x".format(it) }

    private companion object {
        const val SIDE = 256
        const val QUALITY = 88
        const val MARGIN = 1.6f
        const val PART = ".part"
        const val PART_AGE_MS = 60_000L
    }
}
