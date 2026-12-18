// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.common
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream

/** The layout of Android's `AtomicFile`, which wrote these files before. */
class AtomicFile(private val file: File) {
    private val next = File(file.path + ".new")

    /** @throws IOException when there is no file yet. */
    fun read(): ByteArray {
        if (next.exists() && file.exists()) next.delete()
        return file.readBytes()
    }

    fun write(bytes: ByteArray) {
        if (!file.replaceThrough(next) { it.write(bytes) }) throw IOException("Could not replace ${file.name}")
    }
}

/**
 * Writes through [temp], then renames it to this file, so a reader sees the old file or the whole new one. The
 * temporary file is gone afterwards, whatever happened. Returns false when the rename failed.
 */
fun File.replaceThrough(temp: File, write: (OutputStream) -> Unit): Boolean =
    try {
        FileOutputStream(temp).use {
            write(it)
            it.fd.sync()
        }
        temp.renameTo(this)
    } finally {
        temp.delete()
    }
