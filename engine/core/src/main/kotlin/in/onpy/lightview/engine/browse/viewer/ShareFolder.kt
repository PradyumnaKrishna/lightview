// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.browse.viewer
import java.io.File
import java.io.IOException
import java.io.OutputStream

/**
 * Shared files are copies, as Android denies apps hard links, and are kept a day so a receiver that reads late
 * (a mail draft, a queued upload) still finds them. Call on IO.
 */
class ShareFolder(private val dir: File) {
    fun start(): Share {
        val dayAgo = System.currentTimeMillis() - KEPT_MS
        dir.listFiles()?.filter { it.lastModified() < dayAgo }?.forEach { it.deleteRecursively() }
        val folder =
            generateSequence(System.currentTimeMillis()) { it + 1 }
                .map { File(dir, it.toString()) }
                .first { it.mkdirs() }
        return Share(folder)
    }

    fun bytes(): Long = dir.walkBottomUp().filter { it.isFile }.sumOf { it.length() }

    /** Spares files still being written: they land as their share finishes. */
    fun clear() {
        dir.walkBottomUp().filterNot { it.name.endsWith(TEMP) }.forEach { it.delete() }
    }

    class Share internal constructor(private val folder: File) {
        fun copy(file: File, name: String): File = write(name) { out -> file.inputStream().use { it.copyTo(out) } }

        /** Writes through a temporary file, so a receiver never sees a partial one. */
        fun write(name: String, write: (OutputStream) -> Unit): File {
            val target = freeName(safe(name))
            val temp = File(folder, "${target.name}.${System.nanoTime()}$TEMP")
            try {
                temp.outputStream().use(write)
                if (!temp.renameTo(target)) throw IOException("Could not keep ${target.name}")
            } finally {
                temp.delete()
            }
            return target
        }

        private fun freeName(name: String): File {
            val stem = name.substringBeforeLast('.')
            val extension = name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
            return generateSequence(1) { it + 1 }
                .map { n -> File(folder, if (n == 1) name else "$stem ($n)$extension") }
                .first { !it.exists() }
        }

        // Drive allows "/" in names, and a name starting with "." would be hidden.
        private fun safe(name: String): String =
            name
                .replace('/', '_')
                .replace('\u0000', '_')
                .trimStart('.')
                .ifEmpty { "file" }
    }

    private companion object {
        const val KEPT_MS = 24 * 60 * 60 * 1000L

        const val TEMP = ".tmp"
    }
}
