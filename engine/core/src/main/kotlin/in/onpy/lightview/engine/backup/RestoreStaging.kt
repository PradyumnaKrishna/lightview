// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.io.LocalFiles
import `in`.onpy.lightview.engine.store.KeptStore
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipException
import java.util.zip.ZipInputStream

/**
 * Restores a [FullBackup] in two steps, so a restore either applies whole or not at
 * all:
 *
 * 1. [stage] extracts the backup into a staging folder beside the live files while
 *    the engine runs, and only when every file is complete writes a ready marker
 *    (by atomic rename). A half-extracted staging never applies.
 * 2. [applyIfReady], at the next engine start before any database is opened, moves
 *    the staged files over the live ones. It is idempotent: killed half-way, the next
 *    start finishes it, because each step is a rename that is skipped once done and
 *    the marker is removed last.
 *
 * Applying replaces the three databases, the thumbnails and the kept masters; masters
 * come only from the backup, so one without previews leaves none.
 *
 * @param adopt fits the staged catalog and kept store to this phone: always
 *   [forgetDeviceState] (backups made before it was applied at backup time carry
 *   another phone's state), and for a backup without previews ([keepMasters] false)
 *   [forgetMasterFiles]. Opens each database file, which may migrate an older schema,
 *   and closes it.
 */
class RestoreStaging(
    private val files: LocalFiles,
    private val adopt: (catalog: File, kept: File, keepMasters: Boolean) -> Unit,
) {
    private val staging = File(files.root, "restore")
    private val ready = File(staging, "READY")
    private val stagedThumbnails = File(staging, "thumbs")
    private val stagedMasters = File(staging, "masters")

    /** What [stage] made of a file. */
    sealed interface Staged {
        /** Ready: applied at the next engine start. */
        data class Ready(val manifest: BackupManifest) : Staged

        /** Not a complete backup this app can restore; nothing was staged. */
        data class Invalid(val reason: String) : Staged
    }

    /**
     * Extracts the backup in [input] into staging, replacing any earlier staging, and
     * marks it ready. Changes no live file. Reads only entry names it expects, so no
     * entry can be written outside the staging folder.
     *
     * @throws java.io.IOException when [input] cannot be read or staging cannot be
     *   written (the phone is full); staging is removed first.
     */
    fun stage(input: InputStream): Staged {
        staging.deleteRecursively()
        stagedThumbnails.mkdirs()
        stagedMasters.mkdirs()
        var done = false
        try {
            val result =
                try {
                    val buffered = input.buffered()
                    extract(ZipInputStream(buffered)).also {
                        // Read to the end: an encrypted backup proves whole only at its last segment.
                        val sink = ByteArray(BUFFER_BYTES)
                        while (buffered.read(sink) >= 0) Unit
                    }
                } catch (e: ZipException) {
                    Staged.Invalid("The file is damaged: ${e.message}")
                }
            if (result is Staged.Ready) {
                adopt(
                    File(staging, BackupDatabase.Catalog.fileName),
                    File(staging, BackupDatabase.Kept.fileName),
                    result.manifest.includesPreviews,
                )
                val marker = File(staging, "READY.tmp")
                marker.writeText(result.manifest.createdAt.toString())
                Files.move(marker.toPath(), ready.toPath(), StandardCopyOption.ATOMIC_MOVE)
                done = true
            }
            return result
        } finally {
            if (!done) staging.deleteRecursively()
        }
    }

    private fun extract(zip: ZipInputStream): Staged {
        val manifest =
            when (val decoded = FullBackup.readManifest(zip)) {
                is BackupManifest.Decoded.Invalid -> return Staged.Invalid(decoded.reason)
                is BackupManifest.Decoded.Valid -> decoded.manifest
            }
        val databases = BackupDatabase.entries.associateBy { "${FullBackup.DATABASES}${it.fileName}" }
        while (true) {
            val entry = zip.nextEntry ?: break
            val name = entry.name
            val target =
                when {
                    name in databases -> {
                        File(staging, databases.getValue(name).fileName)
                    }

                    name.startsWith(FullBackup.THUMBS) -> {
                        imageIn(stagedThumbnails, name.removePrefix(FullBackup.THUMBS))
                    }

                    name.startsWith(FullBackup.MASTERS) && manifest.includesPreviews -> {
                        imageIn(stagedMasters, name.removePrefix(FullBackup.MASTERS))
                    }

                    else -> {
                        null
                    }
                } ?: return Staged.Invalid("Unexpected file in the backup: $name")
            target.outputStream().use { out ->
                zip.copyTo(out)
                // A power cut after the marker must not leave a database half on disk.
                if (name in databases) out.fd.sync()
            }
        }
        for (db in BackupDatabase.entries) {
            val version = FullBackup.userVersion(File(staging, db.fileName))
            if (version == null) return Staged.Invalid("The backup is incomplete: ${db.fileName} is missing")
            if (version > db.schemaVersion) {
                return Staged.Invalid("Made by a newer version of Light View; update the app first")
            }
        }
        return Staged.Ready(manifest)
    }

    /** A plain WebP file name inside [dir]; null for anything that could leave it. */
    private fun imageIn(dir: File, name: String): File? = if (IMAGE_NAME.matches(name)) File(dir, name) else null

    /**
     * Applies a ready staging over the live files, then removes it; removes a staging
     * that never became ready. Call before any database is opened.
     *
     * @return true when a restore was applied.
     * @throws java.io.IOException when a file cannot be moved; the next start retries.
     */
    fun applyIfReady(): Boolean {
        if (!staging.exists()) return false
        if (!ready.isFile) {
            staging.deleteRecursively()
            return false
        }
        for (db in BackupDatabase.entries) {
            val staged = File(staging, db.fileName)
            val live = files.database(db.fileName)
            if (staged.exists()) {
                // The old write-ahead log belongs to the old file; replayed onto the new one it would corrupt it.
                for (suffix in listOf("-wal", "-shm", "-journal")) File(live.path + suffix).delete()
                move(staged, live)
            }
            // A staged database normally has no log; if one was left, it carries committed pages.
            val stagedWal = File(staged.path + "-wal")
            if (stagedWal.exists()) move(stagedWal, File(live.path + "-wal"))
        }
        replaceFolder(stagedThumbnails, files.thumbnails, File(staging, "old-thumbs"))
        replaceFolder(stagedMasters, files.masters, File(staging, "old-masters"))
        ready.delete()
        staging.deleteRecursively()
        return true
    }

    /** Moves [live] aside into staging (removed with it), then [staged] into its place; skipped once done. */
    private fun replaceFolder(staged: File, live: File, aside: File) {
        if (!staged.exists()) return
        if (live.exists()) move(live, aside)
        live.parentFile.mkdirs()
        move(staged, live)
    }

    private fun move(from: File, to: File) {
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    private companion object {
        /** Preview file names as [in.onpy.lightview.engine.preview.PreviewFiles] makes them. */
        val IMAGE_NAME = Regex("[0-9a-zA-Z._-]+\\.webp")
    }
}

/**
 * Clears what [catalog] and [kept] say about kept master files, so items whose master
 * is not on the phone are downloaded again. Failures stay recorded, so an original
 * known to be undecodable is not downloaded just to fail again.
 */
fun forgetMasterFiles(catalog: CatalogDatabase, kept: KeptStore) {
    catalog.previewQueries.forgetKeptMasters()
    kept.forgetMasterFiles()
}

/**
 * Clears from [catalog] what describes this phone rather than the library, so a backup
 * does not carry it to another phone: the day's download usage and reservations, the
 * run log, and every work attempt with its error (the Sync issues waiting to retry or
 * set aside). Each file is then due afresh. Kept data, the user's choices (including
 * ignored issues), and outcomes decided by a file's content (unreadable, undecodable)
 * stay.
 */
fun forgetDeviceState(catalog: CatalogDatabase) =
    catalog.transaction {
        catalog.downloadUsageQueries.forgetUsage()
        catalog.runLogQueries.forgetAll()
        catalog.workQueries.forgetAttempts()
    }

private const val BUFFER_BYTES = 64 * 1024
