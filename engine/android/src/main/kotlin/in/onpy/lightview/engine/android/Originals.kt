// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import `in`.onpy.lightview.engine.android.preview.AndroidPreviewCodec
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.ReadPattern
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.work.Activity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.file.Files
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
 * @param shareDir where [share] puts the files it hands to another app.
 * @param limitBytes the cache's size, from the user's setting; read on every use.
 */
class Originals internal constructor(
    private val dir: File,
    private val shareDir: File,
    private val resolver: ContentResolver,
    private val activity: Activity,
    private val limitBytes: suspend () -> Long,
) {
    /**
     * The view image of [file], downloading the original first unless cached. For a
     * motion photo only the still's bytes ([stillBytes]) are read.
     */
    suspend fun view(file: OriginalFile, stillBytes: Long?): ViewResult =
        withContext(Dispatchers.IO) {
            val name = keyName(file.contentKey)
            val view = File(dir, "$name.view.jpg")
            if (view.isFile) {
                view.setLastModified(System.currentTimeMillis())
                return@withContext ViewResult.Ready(view, sizeOf(view))
            }
            val original =
                when (
                    val got =
                        download(
                            file,
                            File(
                                dir,
                                if (stillBytes !=
                                    null
                                ) {
                                    "$name.still"
                                } else {
                                    "$name.orig"
                                },
                            ),
                            stillBytes,
                        )
                ) {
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
    suspend fun save(file: OriginalFile, displayName: String, mimeType: String?): SaveResult =
        withContext(Dispatchers.IO) {
            val cached = File(dir, "${keyName(file.contentKey)}.orig")
            try {
                val saved =
                    resolver.saveToDownloads(displayName, mimeType) { out ->
                        if (cached.isFile) {
                            cached.inputStream().use {
                                it.copyTo(
                                    out,
                                )
                            }
                        } else {
                            copyOriginal(file, out, length = null)
                        }
                    }
                when (saved) {
                    is DownloadsWrite.Saved -> SaveResult.Saved(saved.path)
                    is DownloadsWrite.Failed -> SaveResult.Failed(saved.reason)
                }
            } catch (e: SourceException) {
                SaveResult.Unavailable(e.error)
            }
        }

    /**
     * The whole originals of [files], each as a file under its own name, for another
     * app to receive through the share sheet. Each is downloaded into the cache unless
     * already there and linked under its name in a folder of its own ([shareFolder]);
     * two files of one name get "name (2).jpg" and so on.
     *
     * @return one result per file, in order: [SaveResult.Saved] holds its path.
     */
    suspend fun share(files: List<Pair<OriginalFile, String>>): List<SaveResult> =
        withContext(Dispatchers.IO) {
            val folder = shareFolder()
            val kept = mutableSetOf<File>()
            val results =
                files.map { (file, displayName) ->
                    val original =
                        when (val got = download(file, File(dir, "${keyName(file.contentKey)}.orig"), length = null)) {
                            is Downloaded.Failed -> return@map SaveResult.Unavailable(got.error)
                            is Downloaded.Ready -> got.file
                        }
                    kept += original
                    val shared = freeName(folder, displayName)
                    try {
                        // A hard link: the share needs no second copy, and survives the cache evicting the original.
                        Files.createLink(shared.toPath(), original.toPath())
                        SaveResult.Saved(shared.path)
                    } catch (e: IOException) {
                        SaveResult.Failed(e.message ?: "Could not prepare the file")
                    }
                }
            evict(keep = kept)
            results
        }

    /**
     * A new folder in [shareDir] for one share. Shares older than a day are removed first:
     * a receiver that reads late (a mail draft, a queued upload) still finds its files,
     * and old shares don't pile up. Call on IO.
     */
    fun shareFolder(): File {
        val dayAgo = System.currentTimeMillis() - SHARE_KEPT_MS
        shareDir.listFiles()?.filter { it.lastModified() < dayAgo }?.forEach { it.deleteRecursively() }
        return generateSequence(System.currentTimeMillis()) { it + 1 }
            .map { File(shareDir, it.toString()) }
            .first { it.mkdirs() }
    }

    /** [displayName] in [folder], numbered when a file of that name is already there. */
    private fun freeName(folder: File, displayName: String): File {
        val stem = displayName.substringBeforeLast('.')
        val extension = displayName.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
        return generateSequence(1) { it + 1 }
            .map { n -> File(folder, if (n == 1) displayName else "$stem ($n)$extension") }
            .first { !it.exists() }
    }

    fun hasView(contentKey: String): Boolean = File(dir, "${keyName(contentKey)}.view.jpg").isFile

    /** Bytes the cache takes now. */
    fun cachedBytes(): Long = dir.listFiles()?.sumOf { it.length() } ?: 0

    /**
     * Empties the cache; it costs only downloads again. A download in progress keeps its
     * `.tmp` file, so it still lands; a view being opened right now may need reading again.
     */
    fun clear() {
        dir.listFiles()?.filterNot { it.name.endsWith(".tmp") }?.forEach { it.delete() }
    }

    private sealed interface Downloaded {
        class Ready(val file: File) : Downloaded

        class Failed(val error: SourceError) : Downloaded
    }

    private fun download(file: OriginalFile, target: File, length: Long?): Downloaded {
        if (target.isFile) {
            target.setLastModified(System.currentTimeMillis())
            return Downloaded.Ready(target)
        }
        return try {
            writeAtomically(target) { copyOriginal(file, it, length) }
            Downloaded.Ready(target)
        } catch (e: SourceException) {
            Downloaded.Failed(e.error)
        }
    }

    /**
     * Copies the original, or its first [length] bytes, to [out], reporting the bytes
     * to the Activity page.
     *
     * @throws SourceException when the source fails; [out] then holds a partial copy.
     */
    private fun copyOriginal(file: OriginalFile, out: OutputStream, length: Long?) {
        val work = activity.start(Activity.Stage.Opening, file.assetId, file.name)
        try {
            file.source.open(file.locator, ReadPattern.Sequential).use { original ->
                val total = length ?: original.size
                work.expect(total)
                val buffer = ByteBuffer.allocate(COPY_BUFFER)
                var position = 0L
                while (position < total) {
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
        /** How long a share's files stay for its receiver. */
        const val SHARE_KEPT_MS = 24 * 60 * 60 * 1000L

        /** Long edge of a view image: about 12 MP at 4:3, three times the master's detail. */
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
)

sealed interface ViewResult {
    data class Ready(val file: File, val size: Pair<Int, Int>) : ViewResult

    data class Unavailable(val error: SourceError) : ViewResult

    data class Undecodable(val reason: String) : ViewResult
}

/** Outcome of saving or sharing an original; [Saved.where] is the Downloads path, or for sharing the file's path. */
sealed interface SaveResult {
    data class Saved(val where: String) : SaveResult

    data class Unavailable(val error: SourceError) : SaveResult

    data class Failed(val reason: String) : SaveResult
}
