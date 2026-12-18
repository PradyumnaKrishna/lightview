// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.media

import android.content.ContentResolver
import android.content.ContentValues
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.system.ErrnoException
import android.system.OsConstants
import `in`.onpy.lightview.engine.android.engine
import `in`.onpy.lightview.engine.source.Cause
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.time.Clock
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal const val DOWNLOADS_FOLDER = "Downloads/Light View"

internal sealed interface DownloadsWrite<out T> {
    data class Saved<T>(val path: String, val uri: Uri, val bytes: Long, val value: T) : DownloadsWrite<T>

    data class Failed(val reason: String, val cause: Cause = Cause.Unknown) : DownloadsWrite<Nothing>
}

internal fun IOException.ownerCause(): Cause =
    if (generateSequence<Throwable>(this) { it.cause }.any { (it as? ErrnoException)?.errno == OsConstants.ENOSPC }) {
        Cause.NoSpace
    } else {
        Cause.Unreadable
    }

/**
 * MediaStore only, never a document picker that could point into the cloud. The file stays
 * pending (invisible) until [write] returns, and is deleted when it throws.
 */
internal fun <T> ContentResolver.saveToDownloads(
    name: String,
    mimeType: String?,
    write: (OutputStream) -> T,
): DownloadsWrite<T> {
    val values =
        ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            mimeType?.let { put(MediaStore.Downloads.MIME_TYPE, it) }
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Light View")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
    val uri =
        insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: return DownloadsWrite.Failed("Downloads is not available")
    return try {
        val out = Counting(openOutputStream(uri, "w")!!)
        val value = out.use(write)
        update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        DownloadsWrite.Saved("$DOWNLOADS_FOLDER/$name", uri, out.bytes, value)
    } catch (e: Exception) {
        delete(uri, null, null)
        if (e !is IOException) throw e
        DownloadsWrite.Failed(e.message ?: "Could not write the file", e.ownerCause())
    }
}

private class Counting(out: OutputStream) : FilterOutputStream(out) {
    var bytes = 0L
        private set

    override fun write(b: Int) {
        out.write(b)
        bytes++
    }

    // Straight through, rather than FilterOutputStream's byte at a time.
    override fun write(b: ByteArray, off: Int, len: Int) {
        out.write(b, off, len)
        bytes += len
    }
}

// Seconds included, so exports made seconds apart never overwrite each other.
internal fun Clock.fileStamp(): String =
    DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss").format(instant().atZone(ZoneId.systemDefault()))
