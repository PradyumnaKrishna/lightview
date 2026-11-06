// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import `in`.onpy.lightview.engine.android.preview.AndroidPreviewCodec
import `in`.onpy.lightview.engine.source.Cause
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.ReadPattern
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.cause
import `in`.onpy.lightview.engine.work.Activity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlin.math.max
import kotlin.math.min

/**
 * Originals the user asked for: to view in more detail than the master preview, or
 * to save to the phone. User reads: counted in today's usage, never limited by it.
 *
 * Originals never enter the kept stores. Viewing keeps the original's bytes and a view
 * image in a cache of [limitBytes] (oldest removed first; the newest item always
 * stays, so "Off" still shows the one being viewed). The view image is the original
 * decoded by Android, whatever its format (HEIC, RAW), to at most [VIEW_LONG_EDGE]
 * pixels on its long edge: about three times the master's detail in bounded memory.
 *
 * @param shareDir where shares put the files they hand to another app ([ShareFolder]).
 * @param limitBytes the cache's size, from the user's setting; read on every use.
 */
class Originals internal constructor(
    private val dir: File,
    private val shareDir: File,
    private val resolver: ContentResolver,
    private val activity: Activity,
    private val limitBytes: suspend () -> Long,
) {
    private val shares = ShareFolder(shareDir)

    /**
     * The view image of [file], downloading the original first unless cached. For a
     * motion photo only the still's bytes ([OriginalFile.stillBytes]) are read, unless
     * its whole file is already here.
     */
    suspend fun view(file: OriginalFile): ViewResult =
        withContext(Dispatchers.IO) {
            val name = keyName(file.contentKey)
            val view = File(dir, "$name.view.jpg")
            if (view.isFile) {
                view.setLastModified(System.currentTimeMillis())
                return@withContext ViewResult.Ready(view, sizeOf(view))
            }
            val whole = File(dir, "$name.orig")
            val target = if (file.stillBytes == null || whole.isFile) whole else File(dir, "$name.still")
            val original =
                when (val got = download(file, target, until = if (target == whole) null else file.stillBytes)) {
                    is Downloaded.Failed -> return@withContext ViewResult.Unavailable(got.error)
                    is Downloaded.Ready -> got.file
                }
            val bitmap =
                try {
                    AndroidPreviewCodec.decodeSlot.acquire()
                    try {
                        ImageDecoder.decodeBitmap(ImageDecoder.createSource(original)) { decoder, info, _ ->
                            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                            val scale = min(1f, VIEW_LONG_EDGE.toFloat() / max(info.size.width, info.size.height))
                            decoder.setTargetSize((info.size.width * scale).toInt(), (info.size.height * scale).toInt())
                        }
                    } finally {
                        AndroidPreviewCodec.decodeSlot.release()
                    }
                } catch (e: IOException) {
                    return@withContext ViewResult.Undecodable(e.message ?: "This phone cannot decode it")
                } catch (e: IllegalArgumentException) {
                    return@withContext ViewResult.Undecodable(e.message ?: "This phone cannot decode it")
                }
            writeAtomically(view) { bitmap.compress(Bitmap.CompressFormat.JPEG, VIEW_QUALITY, it) }
            val result = ViewResult.Ready(view, bitmap.width to bitmap.height)
            bitmap.recycle()
            evict(keep = setOf(original, view))
            result
        }

    /** Saves the whole original to the phone's `Downloads/Light View`, as [displayName]. */
    suspend fun save(file: OriginalFile, displayName: String, mimeType: String?): ItemExport =
        withContext(Dispatchers.IO) {
            try {
                val saved = resolver.saveToDownloads(displayName, mimeType) { out -> writeOriginal(file, out) }
                when (saved) {
                    is DownloadsWrite.Saved -> ItemExport.Done(saved.path)
                    is DownloadsWrite.Failed -> ItemExport.Failed(saved.cause)
                }
            } catch (e: SourceException) {
                e.error.refusal()
            }
        }

    /**
     * The whole originals of [files], each copied into a new share under its name, for
     * another app to receive through the share sheet. A cached original is copied; any
     * other is downloaded straight into the share, so a large video never takes twice
     * its size ([writeOriginal]). Cancelling stops the download within a megabyte, and
     * its partial file goes.
     *
     * @return one result per file, in order: [ItemExport.Done] holds the shared file's path.
     */
    suspend fun share(files: List<Pair<OriginalFile, String>>): List<ItemExport> =
        withContext(Dispatchers.IO) {
            val job = coroutineContext.job
            val share = shares.start()
            files.map { (file, displayName) ->
                try {
                    ItemExport.Done(share.write(displayName) { writeOriginal(file, it) { job.ensureActive() } }.path)
                } catch (e: SourceException) {
                    e.error.refusal()
                } catch (e: IOException) {
                    ItemExport.Failed(e.ownerCause())
                }
            }
        }

    fun startShare(): ShareFolder.Share = shares.start()

    fun hasView(contentKey: String): Boolean = File(dir, "${keyName(contentKey)}.view.jpg").isFile

    /** Bytes the cache takes now, shares included. */
    fun cachedBytes(): Long = (dir.listFiles()?.sumOf { it.length() } ?: 0) + shares.bytes()

    /**
     * Empties the cache and every share; it costs only downloads again. A download in progress keeps its
     * `.tmp` file, so it still lands; a view being opened right now may need reading again.
     */
    fun clear() {
        dir.listFiles()?.filterNot { it.name.endsWith(".tmp") }?.forEach { it.delete() }
        shares.clear()
    }

    private sealed interface Downloaded {
        class Ready(val file: File) : Downloaded

        class Failed(val error: SourceError) : Downloaded
    }

    /**
     * Writes [file]'s whole original to [out], reading from the cloud only what isn't
     * here: the cached original is copied; a motion photo whose still was viewed starts
     * from that still and downloads only its clip; anything else is downloaded whole.
     * [stillWanted] is asked before each downloaded buffer and throws to stop.
     *
     * @throws SourceException when the source fails; [out] then holds a partial copy.
     */
    private fun writeOriginal(file: OriginalFile, out: OutputStream, stillWanted: () -> Unit = {}) {
        val name = keyName(file.contentKey)
        val whole = File(dir, "$name.orig")
        val still = File(dir, "$name.still")
        val stillBytes = file.stillBytes
        when {
            whole.isFile -> {
                whole.setLastModified(System.currentTimeMillis())
                whole.inputStream().use { it.copyTo(out) }
            }

            stillBytes != null && still.isFile -> {
                still.setLastModified(System.currentTimeMillis())
                still.inputStream().use { it.copyTo(out) }
                copyOriginal(file, out, from = stillBytes, stillWanted = stillWanted)
            }

            else -> {
                copyOriginal(file, out, stillWanted = stillWanted)
            }
        }
    }

    private fun download(file: OriginalFile, target: File, until: Long?): Downloaded {
        if (target.isFile) {
            target.setLastModified(System.currentTimeMillis())
            return Downloaded.Ready(target)
        }
        return try {
            writeAtomically(target) { copyOriginal(file, it, until = until) }
            Downloaded.Ready(target)
        } catch (e: SourceException) {
            Downloaded.Failed(e.error)
        }
    }

    /**
     * Copies the original's bytes [from] up to [until] (its end when null) to [out],
     * reporting them to the Activity page. [stillWanted] is asked before each buffer and
     * throws to stop.
     *
     * @throws SourceException when the source fails; [out] then holds a partial copy.
     */
    private fun copyOriginal(
        file: OriginalFile,
        out: OutputStream,
        from: Long = 0,
        until: Long? = null,
        stillWanted: () -> Unit = {},
    ) {
        val work = activity.start(Activity.Stage.Opening, file.assetId, file.name)
        try {
            file.source.open(file.locator, ReadPattern.Sequential).use { original ->
                val total = until ?: original.size
                work.expect(total - from)
                val buffer = ByteBuffer.allocate(COPY_BUFFER)
                var position = from
                while (position < total) {
                    stillWanted()
                    buffer.clear()
                    buffer.limit(min(COPY_BUFFER.toLong(), total - position).toInt())
                    val n = original.read(position, buffer)
                    if (n <= 0) throw SourceException(SourceError.Changed, "Original shorter than its listed size")
                    out.write(buffer.array(), 0, n)
                    position += n
                    work.read(n)
                }
            }
            work.finish(Activity.Outcome.Done)
        } catch (e: SourceException) {
            work.finish(Activity.Outcome.Failed, e.message)
            throw e
        } catch (e: CancellationException) {
            work.finish(Activity.Outcome.Stopped)
            throw e
        }
    }

    private fun writeAtomically(target: File, write: (OutputStream) -> Unit) {
        dir.mkdirs()
        val temp = File(dir, "${target.name}.${System.nanoTime()}.tmp")
        try {
            temp.outputStream().use(write)
            if (!temp.renameTo(target)) throw IOException("Could not keep ${target.name}")
        } finally {
            temp.delete()
        }
    }

    private suspend fun evict(keep: Set<File>) {
        val limit = limitBytes()
        val files = dir.listFiles()?.filter { it.isFile && it !in keep }?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() } + keep.sumOf { it.length() }
        for (file in files) {
            if (total <= limit) break
            total -= file.length()
            file.delete()
        }
    }

    private fun sizeOf(view: File): Pair<Int, Int> {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(view.path, options)
        return options.outWidth to options.outHeight
    }

    private fun keyName(contentKey: String): String =
        MessageDigest.getInstance("SHA-256").digest(contentKey.toByteArray()).joinToString("") { "%02x".format(it) }

    companion object {
        /** About 12 MP at 4:3, three times the master's detail. */
        const val VIEW_LONG_EDGE = 4096
        private const val VIEW_QUALITY = 92
        private const val COPY_BUFFER = 1 shl 20
    }
}

class OriginalFile(
    val assetId: String,
    val name: String,
    val contentKey: String,
    val locator: String,
    val source: MediaSource,
    /** Null for anything but a motion photo. */
    val stillBytes: Long? = null,
)

sealed interface ViewResult {
    data class Ready(val file: File, val size: Pair<Int, Int>) : ViewResult

    data class Unavailable(val error: SourceError) : ViewResult

    data class Undecodable(val reason: String) : ViewResult
}

sealed interface ItemExport {
    data class Done(val path: String) : ItemExport

    data object Hidden : ItemExport

    data object Gone : ItemExport

    data object WaitingForWifi : ItemExport

    data object NoPreview : ItemExport

    data class Failed(val cause: Cause) : ItemExport
}

internal fun SourceError.refusal(): ItemExport =
    if (this == SourceError.NotFound) ItemExport.Gone else ItemExport.Failed(cause)
