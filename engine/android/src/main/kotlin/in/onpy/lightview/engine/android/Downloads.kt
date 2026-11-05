// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.content.ContentResolver
import android.content.ContentValues
import android.os.Environment
import android.provider.MediaStore
import android.system.ErrnoException
import android.system.OsConstants
import `in`.onpy.lightview.engine.source.Cause
import java.io.IOException
import java.io.OutputStream
import java.time.Clock
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal const val DOWNLOADS_FOLDER = "Downloads/Light View"

internal sealed interface DownloadsWrite<out T> {
    /** Saved at [path], e.g. `Downloads/Light View/…`; [value] is what the writer returned. */
    data class Saved<T>(val path: String, val value: T) : DownloadsWrite<T>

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
        val value = openOutputStream(uri, "w")!!.use(write)
        update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        DownloadsWrite.Saved("$DOWNLOADS_FOLDER/$name", value)
    } catch (e: Exception) {
        delete(uri, null, null)
        if (e !is IOException) throw e
        DownloadsWrite.Failed(e.message ?: "Could not write the file", e.ownerCause())
    }
}

// Seconds included, so exports made seconds apart never overwrite each other.
internal fun Clock.fileStamp(): String =
    DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss").format(instant().atZone(ZoneId.systemDefault()))
