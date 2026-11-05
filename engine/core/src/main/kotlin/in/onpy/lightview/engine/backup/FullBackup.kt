// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup

import `in`.onpy.lightview.engine.io.LocalFiles
import `in`.onpy.lightview.engine.io.readBytesUpTo
import java.io.BufferedInputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.time.Instant
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * A full backup: one zip holding the user's choices, the catalog, the kept store
 * (photo details that cost bandwidth), every thumbnail and, optionally, every master
 * preview, so a new install comes back without indexing or downloading again. It
 * never holds the rclone config or any credential.
 *
 * Entries, in order: [MANIFEST] (so a restore can check the file from its first
 * bytes), `databases/<name>.db` (deflated), `thumbs/<name>.webp` and
 * `masters/<name>.webp` (stored: WebP is already compressed).
 *
 * This phone's own state (download usage, run log, work attempts) is left out: the
 * catalog's snapshot goes through [forgetDeviceState] before it is written.
 *
 * @param snapshot copies a live database into a new file that is consistent at one
 *   moment, while the engine keeps writing; on Android `VACUUM INTO` over a second
 *   connection, which reads in a WAL snapshot and blocks no writer.
 * @param forgetDeviceState opens the catalog snapshot, applies [forgetDeviceState]
 *   to it, and closes it.
 */
class FullBackup(
    private val files: LocalFiles,
    private val snapshot: (database: File, into: File) -> Unit,
    private val forgetDeviceState: (catalog: File) -> Unit,
) {
    /**
     * Writes the backup to [out], streaming: memory use does not grow with its size.
     * The databases are snapshotted first, then the image files are copied; a master's
     * row is written only after its file, so every master a snapshot names is copied.
     * Image files that disappear meanwhile (a superseded thumbnail) are left out.
     *
     * [progress] receives input bytes copied of the total once the snapshots exist;
     * the snapshots themselves take a while on a large kept store.
     *
     * Leaves [out] open; the caller closes it, and discards it when this throws.
     *
     * @throws java.io.IOException when a snapshot or [out] cannot be written, such as
     *   when the phone is full.
     */
    fun write(
        out: OutputStream,
        includePreviews: Boolean,
        createdAt: Instant,
        appVersion: String,
        folders: List<BackupFolder> = emptyList(),
        progress: (written: Long, total: Long) -> Unit,
    ): BackupManifest {
        val work = File(files.root, WORK_DIR)
        work.deleteRecursively()
        work.mkdirs()
        try {
            val databases = BackupDatabase.entries.associateWith { File(work, it.fileName) }
            databases.forEach { (db, into) -> snapshot(files.database(db.fileName), into) }
            forgetDeviceState(databases.getValue(BackupDatabase.Catalog))
            val thumbnails = webpFiles(files.thumbnails)
            val previews = if (includePreviews) webpFiles(files.masters) else emptyList()
            val manifest =
                BackupManifest(
                    createdAt = createdAt,
                    appVersion = appVersion,
                    schemas = databases.mapValues { (_, file) -> userVersion(file) ?: 0 },
                    includesPreviews = includePreviews,
                    databaseBytes = databases.values.sumOf { it.length() },
                    thumbnails = thumbnails.size,
                    thumbnailBytes = thumbnails.sumOf { it.length() },
                    previews = previews.size,
                    previewBytes = previews.sumOf { it.length() },
                    folders = folders,
                )
            val total = manifest.databaseBytes + manifest.thumbnailBytes + manifest.previewBytes
            var written = 0L
            progress(0, total)
            val zip = ZipOutputStream(out.buffered(BUFFER))
            zip.putNextEntry(ZipEntry(MANIFEST))
            zip.write(manifest.encode().toByteArray())
            zip.closeEntry()
            databases.forEach { (db, file) ->
                zip.putNextEntry(ZipEntry("$DATABASES${db.fileName}"))
                file.inputStream().use { input ->
                    val buffer = ByteArray(BUFFER)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        zip.write(buffer, 0, n)
                        written += n
                        progress(written, total)
                    }
                }
                zip.closeEntry()
                // Free the space early: the kept store's snapshot can be large.
                file.delete()
            }
            for ((folder, list) in listOf(THUMBS to thumbnails, MASTERS to previews)) {
                for (file in list) {
                    // Previews are at most about 1440 px, so one is read whole: a stored
                    // entry needs its CRC first, and a file read whole cannot vanish halfway.
                    val bytes =
                        try {
                            file.readBytes()
                        } catch (_: FileNotFoundException) {
                            continue
                        }
                    zip.putNextEntry(stored("$folder${file.name}", bytes))
                    zip.write(bytes)
                    zip.closeEntry()
                    written += bytes.size
                    progress(written, total)
                }
            }
            zip.finish()
            zip.flush()
            return manifest
        } finally {
            work.deleteRecursively()
        }
    }

    private fun stored(name: String, bytes: ByteArray) =
        ZipEntry(name).apply {
            method = ZipEntry.STORED
            size = bytes.size.toLong()
            compressedSize = bytes.size.toLong()
            crc = CRC32().also { it.update(bytes) }.value
        }

    /** What [peek] found at the start of a file. */
    sealed interface Peeked {
        /** Not a zip; possibly a choices export, which its own import checks. */
        data object NotABackup : Peeked

        data class Backup(val manifest: BackupManifest) : Peeked

        data class Invalid(val reason: String) : Peeked
    }

    companion object {
        const val MANIFEST = "manifest.json"
        internal const val DATABASES = "databases/"
        internal const val THUMBS = "thumbs/"
        internal const val MASTERS = "masters/"
        private const val WORK_DIR = "backup-work"
        private const val BUFFER = 64 * 1024

        /** Far beyond any manifest; a larger first entry is not one. */
        private const val MAX_MANIFEST_BYTES = 64 * 1024

        /**
         * Reads only the start of [input]: whether it is a zip and, if so, its manifest,
         * checked by [BackupManifest.decode]. Changes nothing.
         *
         * @throws java.io.IOException when [input] cannot be read.
         */
        fun peek(input: InputStream): Peeked {
            val buffered = BufferedInputStream(input)
            buffered.mark(ZIP_MAGIC.size)
            val start = buffered.readBytesUpTo(ZIP_MAGIC.size)
            if (!start.contentEquals(ZIP_MAGIC)) return Peeked.NotABackup
            buffered.reset()
            return try {
                when (val decoded = readManifest(ZipInputStream(buffered))) {
                    is BackupManifest.Decoded.Valid -> Peeked.Backup(decoded.manifest)
                    is BackupManifest.Decoded.Invalid -> Peeked.Invalid(decoded.reason)
                }
            } catch (e: ZipException) {
                Peeked.Invalid("The file is damaged: ${e.message}")
            }
        }

        /** Reads the first entry of [zip], which must be the manifest. */
        internal fun readManifest(zip: ZipInputStream): BackupManifest.Decoded {
            val first = zip.nextEntry
            if (first?.name != MANIFEST) return BackupManifest.Decoded.Invalid("Not a Light View backup")
            val bytes = zip.readBytesUpTo(MAX_MANIFEST_BYTES + 1)
            if (bytes.size > MAX_MANIFEST_BYTES) return BackupManifest.Decoded.Invalid("Not a Light View backup")
            return BackupManifest.decode(bytes.decodeToString())
        }

        /**
         * A database file's schema version, from its header (`user_version` is the
         * big-endian integer at byte 60); null when [file] is not an SQLite database.
         */
        internal fun userVersion(file: File): Long? {
            if (file.length() < SQLITE_HEADER_BYTES) return null
            val header = ByteArray(SQLITE_HEADER_BYTES)
            RandomAccessFile(file, "r").use { it.readFully(header) }
            if (!header.copyOf(SQLITE_MAGIC.size).contentEquals(SQLITE_MAGIC)) return null
            return (60 until 64).fold(0L) { acc, i -> (acc shl 8) or (header[i].toLong() and 0xff) }
        }

        private fun webpFiles(dir: File): List<File> =
            dir.listFiles { file -> file.isFile && file.name.endsWith(".webp") }.orEmpty().sortedBy { it.name }

        private val ZIP_MAGIC = byteArrayOf(0x50, 0x4b, 0x03, 0x04)
        private val SQLITE_MAGIC = "SQLite format 3\u0000".toByteArray()
        private const val SQLITE_HEADER_BYTES = 100
    }
}
