// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.smart

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import `in`.onpy.lightview.engine.android.media.sampleSize
import `in`.onpy.lightview.engine.android.platform.EngineLog
import `in`.onpy.lightview.engine.data.identity.FaceBox
import `in`.onpy.lightview.engine.data.identity.FaceKey
import `in`.onpy.lightview.engine.data.kept.PreviewFiles
import `in`.onpy.lightview.engine.smart.FaceImages
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// Made once per face key and preview, so a preview made again gets new crops.
// A phone photo without a kept preview is cut from its original, read where it is.
internal class FaceCrops(
    private val dir: File,
    private val files: PreviewFiles,
    private val originals: UprightOriginals,
) : FaceImages {
    override fun cached(face: FaceKey, contentKey: String): File? {
        val master = files.master(contentKey)
        val out = if (master.isFile) masterCrop(face, master) else phoneCrop(face, contentKey)
        return out.takeIf { it.isFile }
    }

    override fun crop(face: FaceKey, contentKey: String, phoneId: Long?): File? {
        val master = files.master(contentKey)
        if (!master.isFile) return phoneId?.let { cropOriginal(face, contentKey, it) }
        val out = masterCrop(face, master)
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
    override fun prune(faces: Collection<String>) {
        val all = dir.listFiles()?.takeIf { it.isNotEmpty() } ?: return
        val (crops, partial) = all.partition { it.name.endsWith(".jpg") }
        val stale = System.currentTimeMillis() - PART_AGE_MS
        partial.filter { it.lastModified() < stale }.forEach(File::delete)
        val live = faces.mapTo(HashSet()) { name(it) }
        crops.groupBy { it.name.substringBefore('-') }.forEach { (face, its) ->
            val kept = if (face in live) its.maxBy(::masterTime) else null
            its.filter { it !== kept }.forEach(File::delete)
        }
    }

    private fun masterCrop(face: FaceKey, master: File): File =
        File(dir, "${name(face.toString())}-${master.lastModified().toString(36)}-${master.length().toString(36)}.jpg")

    private fun phoneCrop(face: FaceKey, contentKey: String): File =
        File(dir, "${name(face.toString())}-${name(contentKey)}.jpg")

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
        val decoder = BitmapRegionDecoder.newInstance(master.path)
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

    /** A phone photo's: decoded whole and upright, at the size that gives the face [SIDE] pixels, then cut. */
    private fun cropOriginal(face: FaceKey, contentKey: String, phoneId: Long): File? {
        val out = phoneCrop(face, contentKey)
        if (out.isFile) return out
        val bitmap = cutOriginal(face, phoneId) ?: return null
        return try {
            dir.mkdirs()
            val partial = File.createTempFile("crop", PART, dir)
            try {
                partial.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, QUALITY, it) }
                if (partial.renameTo(out)) out else null
            } finally {
                partial.delete()
            }
        } catch (e: IOException) {
            EngineLog.error("face crop failed", e)
            null
        } finally {
            bitmap.recycle()
        }
    }

    private fun cutOriginal(face: FaceKey, phoneId: Long): Bitmap? {
        val box = face.box
        val scale = FaceBox.SCALE.toFloat()
        val share = max(box.x1 - box.x0, box.y1 - box.y0) / scale * MARGIN
        val longSide = (SIDE / share.coerceAtLeast(MIN_SHARE)).roundToInt()
        val whole = originals.upright(phoneId, longSide) ?: return null
        try {
            val w = whole.width
            val h = whole.height
            val cx = (box.x0 + box.x1) / 2f / scale * w
            val cy = (box.y0 + box.y1) / 2f / scale * h
            val half =
                min(
                    max((box.x1 - box.x0) / scale * w, (box.y1 - box.y0) / scale * h) * MARGIN / 2,
                    min(w, h) / 2f,
                )
            val left = (cx - half).coerceIn(0f, w - 2 * half).roundToInt()
            val top = (cy - half).coerceIn(0f, h - 2 * half).roundToInt()
            val size = (2 * half).roundToInt().coerceIn(1, min(w - left, h - top))
            val cut = Bitmap.createBitmap(whole, left, top, size, size)
            return Bitmap.createScaledBitmap(cut, SIDE, SIDE, true).also {
                if (it !== cut &&
                    cut !== whole
                ) {
                    cut.recycle()
                }
            }
        } finally {
            whole.recycle()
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

        /** A face this small of its photo is cut from a decode no larger than [SIDE] / this. */
        const val MIN_SHARE = 0.06f
        const val QUALITY = 88
        const val MARGIN = 1.6f
        const val PART = ".part"
        const val PART_AGE_MS = 60_000L
    }
}

/** A phone photo decoded upright, its long side about [longSide] pixels; null when it can't be read. */
internal fun interface UprightOriginals {
    fun upright(phoneId: Long, longSide: Int): Bitmap?
}
