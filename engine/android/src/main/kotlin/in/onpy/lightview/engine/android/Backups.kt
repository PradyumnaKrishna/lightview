// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.content.ContentResolver
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.net.Uri
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import `in`.onpy.lightview.engine.backup.BackupManifest
import `in`.onpy.lightview.engine.backup.FullBackup
import `in`.onpy.lightview.engine.backup.RestoreStaging
import `in`.onpy.lightview.engine.backup.forgetDeviceState
import `in`.onpy.lightview.engine.backup.forgetMasterFiles
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.openCatalog
import `in`.onpy.lightview.engine.catalog.openKept
import `in`.onpy.lightview.engine.io.LocalFiles
import `in`.onpy.lightview.engine.kept.db.KeptDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.time.Clock

/**
 * Full backups of the library on this phone ([FullBackup]) and restoring them
 * ([RestoreStaging]), with choices exports going through [Choices].
 *
 * A backup is written only to `Downloads/Light View/`, through MediaStore; a restore
 * reads the file the user picked, once, and stages it for the next start. Neither
 * touches the cloud source. Neither carries this phone's own state ([forgetDeviceState])
 * or the rclone config: folders read through rclone, or whose folder grant does not
 * survive a reinstall, need attention after a restore, which the status already reports.
 */
class Backups internal constructor(
    private val context: Context,
    private val files: LocalFiles,
    private val choices: Choices,
    private val resolver: ContentResolver,
    private val clock: Clock,
) {
    private val writing = Mutex()
    private val progress = MutableStateFlow<BackupProgress?>(null)
    private val staging = restoreStaging(context, files)

    /** How far the backup being written is; null when none is. */
    fun progress(): BackupProgress? = progress.value

    /**
     * Writes a full backup to `Downloads/Light View/lightview-backup-<local time>.zip`:
     * the three databases, every thumbnail and, when [includePreviews], every kept
     * preview. The engine keeps working meanwhile. A failed backup leaves no file.
     */
    suspend fun export(includePreviews: Boolean): BackupResult =
        withContext(Dispatchers.IO) {
            if (!writing.tryLock()) return@withContext BackupResult.Failed("A backup is already being made")
            try {
                progress.value = BackupProgress(0, 0)
                val backup = FullBackup(files, ::snapshot, ::forgetDeviceStateIn)
                val name = "lightview-backup-${clock.fileStamp()}.zip"
                val saved =
                    resolver.saveToDownloads(name, "application/zip") { out ->
                        backup.write(out, includePreviews, clock.instant(), appVersion()) { written, total ->
                            progress.value = BackupProgress(written, total)
                        }
                    }
                when (saved) {
                    is DownloadsWrite.Saved -> BackupResult.Saved(saved.path, saved.value)
                    is DownloadsWrite.Failed -> BackupResult.Failed(saved.reason)
                }
            } finally {
                progress.value = null
                writing.unlock()
            }
        }

    /**
     * Looks at a file the user picked to restore from: a choices export is merged
     * into the choices right away (as [Choices.import]); a full backup is only checked
     * and described, changing nothing until [stage].
     */
    suspend fun open(file: Uri): RestoreFile =
        withContext(Dispatchers.IO) {
            val peeked =
                read(file) { FullBackup.peek(it) }.let {
                    when (it) {
                        is Read.Done -> it.value
                        is Read.Failed -> return@withContext RestoreFile.Unreadable(it.reason)
                    }
                }
            when (peeked) {
                FullBackup.Peeked.NotABackup -> RestoreFile.Choices(choices.import(file))
                is FullBackup.Peeked.Backup -> RestoreFile.Backup(peeked.manifest)
                is FullBackup.Peeked.Invalid -> RestoreFile.Invalid(peeked.reason)
            }
        }

    /**
     * Extracts the full backup in [file] beside the live library, to replace it at the
     * next start of the app; until then nothing changes. A backup without previews is
     * staged with its records of them cleared, so they are downloaded again.
     */
    suspend fun stage(file: Uri): StageResult =
        withContext(Dispatchers.IO) {
            when (val read = read(file) { staging.stage(it) }) {
                is Read.Failed -> {
                    StageResult.Failed(read.reason)
                }

                is Read.Done -> {
                    when (val staged = read.value) {
                        is RestoreStaging.Staged.Ready -> StageResult.Staged
                        is RestoreStaging.Staged.Invalid -> StageResult.Invalid(staged.reason)
                    }
                }
            }
        }

    private sealed interface Read<out T> {
        data class Done<T>(val value: T) : Read<T>

        data class Failed(val reason: String) : Read<Nothing>
    }

    /** Reads a picked file once; a file that cannot be opened or read becomes [Read.Failed]. */
    private fun <T> read(file: Uri, use: (InputStream) -> T): Read<T> =
        try {
            resolver.openInputStream(file)?.use { Read.Done(use(it)) } ?: Read.Failed("The file could not be opened")
        } catch (e: IOException) {
            Read.Failed(e.message ?: "The file could not be read")
        } catch (e: SecurityException) {
            Read.Failed(e.message ?: "No access to the file")
        }

    /**
     * Copies a live database with `VACUUM INTO` over a connection of its own: it reads
     * one committed state in WAL mode, so the engine's writers are not blocked.
     */
    private fun snapshot(database: File, into: File) {
        try {
            SQLiteDatabase
                .openDatabase(
                    database.path,
                    null,
                    SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING,
                ).use { it.execSQL("VACUUM INTO ?", arrayOf(into.path)) }
        } catch (e: SQLiteException) {
            // Most often the phone is full; reported like any failed write.
            throw IOException("Could not copy ${database.name}: ${e.message}", e)
        }
    }

    /**
     * Clears this phone's state from a catalog snapshot, then compacts it so the cleared
     * rows are not left in free pages of the file.
     */
    private fun forgetDeviceStateIn(catalog: File) {
        val driver = AndroidSqliteDriver(CatalogDatabase.Schema, context, catalog.path)
        try {
            forgetDeviceState(openCatalog(driver))
            driver.execute(null, "VACUUM", 0)
        } finally {
            driver.close()
        }
    }

    private fun appVersion(): String =
        context.packageManager
            .getPackageInfo(context.packageName, 0)
            .versionName
            .orEmpty()

    internal companion object {
        /** The restore staging over the engine's files, as both [Backups] and engine start use it. */
        fun restoreStaging(context: Context, files: LocalFiles) =
            RestoreStaging(files) { catalog, kept, keepMasters ->
                // Opening migrates a backup made by an older version first.
                val catalogDriver = AndroidSqliteDriver(CatalogDatabase.Schema, context, catalog.path)
                val keptDriver = AndroidSqliteDriver(KeptDatabase.Schema, context, kept.path)
                try {
                    val catalogDb = openCatalog(catalogDriver)
                    forgetDeviceState(catalogDb)
                    if (!keepMasters) forgetMasterFiles(catalogDb, openKept(keptDriver))
                } finally {
                    catalogDriver.close()
                    keptDriver.close()
                }
            }
    }
}

/** Input bytes copied of [total]; [total] is 0 while the databases are still being copied. */
data class BackupProgress(val written: Long, val total: Long)

sealed interface BackupResult {
    data class Saved(val path: String, val manifest: BackupManifest) : BackupResult

    data class Failed(val reason: String) : BackupResult
}

/** What a file picked for [Backups.open] turned out to be. */
sealed interface RestoreFile {
    /** A choices export, already merged. */
    data class Choices(val result: ImportResult) : RestoreFile

    /** A full backup this app can restore; nothing changed yet. */
    data class Backup(val manifest: BackupManifest) : RestoreFile

    /** A zip that is not a backup this app can restore. */
    data class Invalid(val reason: String) : RestoreFile

    data class Unreadable(val reason: String) : RestoreFile
}

sealed interface StageResult {
    /** Applied at the next start of the app. */
    data object Staged : StageResult

    data class Invalid(val reason: String) : StageResult

    /** The file could not be read, or the phone has no room to extract it. */
    data class Failed(val reason: String) : StageResult
}
