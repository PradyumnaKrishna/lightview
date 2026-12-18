// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.data.kept
import `in`.onpy.lightview.engine.common.toHex
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

/**
 * Named by a hash of the content key: keys contain paths, which are neither safe nor private file names.
 *
 * @param masterDir masters cost a download and are never deleted by the engine.
 */
class PreviewFiles(private val masterDir: File, private val thumbnailDir: File) {
    fun master(contentKey: String) = File(masterDir, "${nameOf(contentKey)}.webp")

    /** The name changes with tier and version, so an image cache keyed by path never shows a stale one. */
    fun thumbnail(contentKey: String, tier: String, version: Long) =
        File(thumbnailDir, "${nameOf(contentKey)}-$tier-v$version.webp")

    /** A reader sees either the old file or the complete new one; record it in a database only after this returns. */
    fun write(target: File, bytes: ByteArray) {
        target.parentFile.mkdirs()
        // A unique temp name, as two passes may render the same thumbnail at once.
        val temp = File.createTempFile(target.name, ".tmp", target.parentFile)
        FileOutputStream(temp).use {
            it.write(bytes)
            it.fd.sync()
        }
        check(temp.renameTo(target)) { "Cannot move $temp into place" }
    }

    private fun nameOf(contentKey: String): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(contentKey.toByteArray())
            .toHex()
}
