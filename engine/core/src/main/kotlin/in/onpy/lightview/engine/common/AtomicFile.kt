// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.common
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** The layout of Android's `AtomicFile`, which wrote these files before. */
class AtomicFile(private val file: File) {
    private val next = File(file.path + ".new")

    /** @throws IOException when there is no file yet. */
    fun read(): ByteArray {
        if (next.exists() && file.exists()) next.delete()
        return file.readBytes()
    }

    fun write(bytes: ByteArray) {
        try {
            FileOutputStream(next).use {
                it.write(bytes)
                it.fd.sync()
            }
            if (!next.renameTo(file)) throw IOException("Could not replace ${file.name}")
        } catch (e: IOException) {
            next.delete()
            throw e
        }
    }
}
