// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.media

import android.content.ContentResolver
import android.content.ContentValues
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import `in`.onpy.lightview.engine.source.Cause
import `in`.onpy.lightview.engine.source.ownerCause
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
        try {
            insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        } catch (e: Exception) {
            if (e !is IOException && e !is IllegalStateException && e !is SecurityException) throw e
            return DownloadsWrite.Failed(e.message ?: "Downloads is not available")
        } ?: return DownloadsWrite.Failed("Downloads is not available")
    return try {
        val raw = openOutputStream(uri, "w") ?: throw IOException("Downloads did not open a stream")
        val out = Counting(raw)
        val value = out.use(write)
        val published = update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        if (published < 1) throw IOException("Could not publish file in Downloads")
        DownloadsWrite.Saved("$DOWNLOADS_FOLDER/$name", uri, out.bytes, value)
    } catch (e: Exception) {
        try {
            delete(uri, null, null)
        } catch (_: Exception) {
        }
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
