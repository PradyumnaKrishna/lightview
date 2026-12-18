// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.media

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import `in`.onpy.lightview.engine.android.backup.read
import `in`.onpy.lightview.engine.android.media.AndroidPreviewCodec
import `in`.onpy.lightview.engine.browse.viewer.ShareFolder
import `in`.onpy.lightview.engine.common.toHex
import `in`.onpy.lightview.engine.source.Cause
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.ReadPattern
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.cause
import `in`.onpy.lightview.engine.system.settings.OriginalCache
import `in`.onpy.lightview.engine.work.Activity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlin.math.max
import kotlin.math.min

/**
 * Each original is downloaded once into a cache that viewing, saving and sharing all read, so a
 * share after a view downloads nothing. The file just used always stays, even under a zero limit.
 */
class Originals internal constructor(
    private val dir: File,
    private val shareDir: File,
    private val resolver: ContentResolver,
    private val activity: Activity,
) : OriginalCache {
    internal constructor(context: Context, activity: Activity) :
        this(File(context.cacheDir, "originals"), File(context.cacheDir, "shared"), context.contentResolver, activity)

    @Volatile private var limit = Long.MAX_VALUE

    private val shares = ShareFolder(shareDir)

    // Striped by key, so memory stays bounded.
    private val locks = Array(LOCK_STRIPES) { Mutex() }

    suspend fun view(file: OriginalFile, tracker: OwnerDownloads.Tracker? = null): ViewResult =
        withContext(Dispatchers.IO) {
            val name = keyName(file.contentKey)
            val view = File(dir, "$name.view.jpg")
            if (view.isFile) {
                view.setLastModified(System.currentTimeMillis())
                return@withContext ViewResult.Ready(view, sizeOf(view))
            }
            val original =
                try {
                    if (file.stillBytes == null ||
                        File(dir, "$name.orig").isFile
                    ) {
                        cachedOriginal(file, tracker)
                    } else {
                        cachedStill(file, tracker)
                    }
                } catch (e: SourceException) {
                    return@withContext ViewResult.Unavailable(e.error)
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

    suspend fun save(
        file: OriginalFile,
        displayName: String,
        mimeType: String?,
        tracker: OwnerDownloads.Tracker? = null,
    ): ItemExport =
        withContext(Dispatchers.IO) {
            val job = coroutineContext.job
            val original =
                try {
                    cachedOriginal(file, tracker) { job.ensureActive() }
                } catch (e: SourceException) {
                    return@withContext e.error.refusal()
                } catch (e: IOException) {
                    return@withContext ItemExport.Failed(e.ownerCause())
                }
            val saved =
                resolver.saveToDownloads(
                    displayName,
                    mimeType,
                ) { out -> original.inputStream().use { it.copyTo(out) } }
            evict(keep = setOf(original))
            tracker?.fileDone(original.length())
            when (saved) {
                is DownloadsWrite.Saved -> ItemExport.Done(saved.path)
                is DownloadsWrite.Failed -> ItemExport.Failed(saved.cause)
            }
        }

    // While the share is kept (a day), a file takes its size twice: the cached original and the copy.
    suspend fun share(
        files: List<Pair<OriginalFile, String>>,
        tracker: OwnerDownloads.Tracker? = null,
    ): List<ItemExport> =
        withContext(Dispatchers.IO) {
            val job = coroutineContext.job
            val share = shares.start()
            files.map { (file, displayName) ->
                try {
                    val original = cachedOriginal(file, tracker) { job.ensureActive() }
                    val shared = share.copy(original, displayName)
                    evict(keep = setOf(original))
                    ItemExport.Done(shared.path)
                } catch (e: SourceException) {
                    e.error.refusal()
                } catch (e: IOException) {
                    ItemExport.Failed(e.ownerCause())
                }.also { tracker?.fileDone(file.size) }
            }
        }

    fun startShare(): ShareFolder.Share = shares.start()

    fun hasView(contentKey: String): Boolean = File(dir, "${keyName(contentKey)}.view.jpg").isFile

    override fun cachedBytes(): Long = (dir.listFiles()?.sumOf { it.length() } ?: 0) + shares.bytes()

    override fun limit(bytes: Long) {
        limit = bytes
    }

    // A download in progress keeps its `.tmp` file, so it still lands.
    override fun clear() {
        dir.listFiles()?.filterNot { it.name.endsWith(".tmp") }?.forEach { it.delete() }
        shares.clear()
    }

    // A motion photo whose still was viewed downloads only its clip, after the cached still.
    private suspend fun cachedOriginal(
        file: OriginalFile,
        tracker: OwnerDownloads.Tracker?,
        stillWanted: () -> Unit = {},
    ): File {
        val name = keyName(file.contentKey)
        val whole = File(dir, "$name.orig")
        return lockFor(name).withLock {
            if (whole.isFile) {
                whole.setLastModified(System.currentTimeMillis())
                return@withLock whole
            }
            val still = File(dir, "$name.still")
            val stillBytes = file.stillBytes
            writeAtomically(whole) { out ->
                if (stillBytes != null && still.isFile) {
                    still.inputStream().use { it.copyTo(out) }
                    copyOriginal(file, out, from = stillBytes, tracker = tracker, stillWanted = stillWanted)
                } else {
                    copyOriginal(file, out, tracker = tracker, stillWanted = stillWanted)
                }
            }
            still.delete()
            whole
        }
    }

    private suspend fun cachedStill(file: OriginalFile, tracker: OwnerDownloads.Tracker?): File {
        val name = keyName(file.contentKey)
        val still = File(dir, "$name.still")
        return lockFor(name).withLock {
            if (still.isFile) {
                still.setLastModified(System.currentTimeMillis())
            } else {
                writeAtomically(still) { copyOriginal(file, it, until = file.stillBytes, tracker = tracker) }
            }
            still
        }
    }

    private fun lockFor(name: String): Mutex = locks[Math.floorMod(name.hashCode(), LOCK_STRIPES)]

    private fun copyOriginal(
        file: OriginalFile,
        out: OutputStream,
        from: Long = 0,
        until: Long? = null,
        tracker: OwnerDownloads.Tracker? = null,
        stillWanted: () -> Unit = {},
    ) {
        val work = activity.startRead(file.assetId, file.name)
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
                    tracker?.bytes(n)
                }
            }
            work.finish(Activity.Outcome.Done)
        } catch (e: SourceException) {
            work.finish(Activity.Outcome.Failed, Activity.Why.Source(e.error.cause))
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

    private fun evict(keep: Set<File>) {
        val max = limit
        val files = dir.listFiles()?.filter { it.isFile && it !in keep }?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() } + keep.sumOf { it.length() }
        for (file in files) {
            if (total <= max) break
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
        MessageDigest.getInstance("SHA-256").digest(contentKey.toByteArray()).toHex()

    companion object {
        /** About 12 MP at 4:3, three times the master's detail. */
        const val VIEW_LONG_EDGE = 4096
        private const val VIEW_QUALITY = 92
        private const val COPY_BUFFER = 1 shl 20
        private const val LOCK_STRIPES = 16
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
    val size: Long = 0,
)

sealed interface ViewResult {
    data class Ready(val file: File, val size: Pair<Int, Int>) : ViewResult

    data class Unavailable(val error: SourceError) : ViewResult

    data class Undecodable(val reason: String) : ViewResult
}

sealed interface ItemExport {
    data class Done(val path: String) : ItemExport

    /** The phone's own file, shared from where it is and never copied. */
    data class OnPhone(val uri: String, val mimeType: String?) : ItemExport

    data object Hidden : ItemExport

    data object Gone : ItemExport

    data object WaitingForWifi : ItemExport

    data object NoPreview : ItemExport

    data class Failed(val cause: Cause) : ItemExport
}

internal fun SourceError.refusal(): ItemExport =
    if (this == SourceError.NotFound) ItemExport.Gone else ItemExport.Failed(cause)
