// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.content.ContentResolver
import android.content.ContentValues
import android.os.Environment
import android.provider.MediaStore
import java.io.IOException
import java.io.OutputStream
import java.time.Clock
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal sealed interface DownloadsWrite<out T> {
    /** Saved at [path], e.g. `Downloads/Light View/…`; [value] is what the writer returned. */
    data class Saved<T>(val path: String, val value: T) : DownloadsWrite<T>

    data class Failed(val reason: String) : DownloadsWrite<Nothing>
}

/**
 * Writes a new file to `Downloads/Light View/` through MediaStore, the one place the
 * app writes outside its own storage; never through a document picker that could
 * point into the cloud. The file stays pending (invisible) until [write] returns,
 * and is deleted when it throws an [IOException], such as when the phone is full.
 * Call off the main thread.
 */
internal fun <T> ContentResolver.saveToDownloads(
    name: String,
    mimeType: String,
    write: (OutputStream) -> T,
): DownloadsWrite<T> {
    val values =
        ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, mimeType)
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Light View")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
    val uri =
        insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: return DownloadsWrite.Failed("Downloads is not available")
    return try {
        val value = openOutputStream(uri, "w")!!.use(write)
        update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        DownloadsWrite.Saved("Downloads/Light View/$name", value)
    } catch (e: IOException) {
        delete(uri, null, null)
        DownloadsWrite.Failed(e.message ?: "Could not write the file")
    }
}

// Seconds included, so exports made seconds apart never overwrite each other.
internal fun Clock.fileStamp(): String =
    DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss").format(instant().atZone(ZoneId.systemDefault()))
