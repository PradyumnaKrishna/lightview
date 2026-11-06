// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.content.ContentResolver
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.net.Uri
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import `in`.onpy.lightview.engine.backup.BackupCipher
import `in`.onpy.lightview.engine.backup.BackupDatabase
import `in`.onpy.lightview.engine.backup.BackupFolder
import `in`.onpy.lightview.engine.backup.BackupManifest
import `in`.onpy.lightview.engine.backup.FullBackup
import `in`.onpy.lightview.engine.backup.RestoreStaging
import `in`.onpy.lightview.engine.backup.forgetDeviceState
import `in`.onpy.lightview.engine.backup.forgetMasterFiles
import `in`.onpy.lightview.engine.catalog.CatalogSchema
import `in`.onpy.lightview.engine.catalog.openCatalog
import `in`.onpy.lightview.engine.catalog.openKept
import `in`.onpy.lightview.engine.io.LocalFiles
import `in`.onpy.lightview.engine.kept.db.KeptDatabase
import `in`.onpy.lightview.engine.source.Cause
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FilterInputStream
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
 * or the crypt config and Drive sign-in: after a restore the user signs in and imports
 * the config again, which the status reports.
 */
class Backups internal constructor(
    private val context: Context,
    private val files: LocalFiles,
    private val choices: Choices,
    private val keys: BackupKeys,
    private val resolver: ContentResolver,
    private val clock: Clock,
    /** The library's folders now, named in each backup and compared on restore. */
    private val folders: () -> List<BackupFolder>,
) {
    private val writing = Mutex()
    private val progress = MutableStateFlow<BackupProgress?>(null)
    private val restoring = MutableStateFlow<BackupProgress?>(null)
    private val staging = restoreStaging(context, files)

    /** A new passphrase to show the user once, in groups of five digits. */
    fun newPassphrase(): String = keys.newPassphrase()

    /** Whether backups and choices exports can be made: the user set their passphrase. */
    fun hasPassphrase(): Boolean = keys.hasPassphrase()

    /** Keeps the key for [passphrase]; later backups and exports need no prompt. */
    suspend fun setPassphrase(passphrase: String) = keys.setPassphrase(passphrase)

    /** Where backups and exports are saved, as the user finds it in Files. */
    val folder: String get() = DOWNLOADS_FOLDER

    /**
     * About what each kind of backup writes, from what the phone holds now: the three
     * databases and the thumbnails, the previews too, or the choices alone (a choices
     * export lists the user's choices database in full).
     */
    suspend fun sizes(): BackupSizes =
        withContext(Dispatchers.IO) {
            fun size(file: File) = file.walkBottomUp().filter { it.isFile }.sumOf { it.length() }
            val library = BackupDatabase.entries.sumOf { files.database(it.fileName).length() } + size(files.thumbnails)
            BackupSizes(
                library = library,
                withPreviews = library + size(files.masters),
                choices = files.database(BackupDatabase.User.fileName).length(),
            )
        }

    /** How far the backup being written is; null when none is. */
    fun progress(): BackupProgress? = progress.value

    /** How far the restore being staged is: bytes of the picked file read; null when none is. */
    fun restoreProgress(): BackupProgress? = restoring.value

    /**
     * Writes a full backup, encrypted with the user's key, to
     * `Downloads/Light View/lightview-backup-<local time>.lvbackup`: the three databases,
     * every thumbnail and, when [includePreviews], every kept preview. The engine keeps
     * working meanwhile. A failed backup leaves no file.
     */
    suspend fun export(includePreviews: Boolean): BackupResult =
        withContext(Dispatchers.IO) {
            val key = keys.kept() ?: return@withContext BackupResult.NeedsPassphrase
            if (!writing.tryLock()) {
                return@withContext BackupResult.Failed(
                    "A backup is already being made",
                    Cause.Unknown,
                )
            }
            try {
                progress.value = BackupProgress(0, 0)
                val backup = FullBackup(files, ::snapshot, ::forgetDeviceStateIn)
                val name = "lightview-backup-${clock.fileStamp()}.lvbackup"
                val saved =
                    resolver.saveToDownloads(name, "application/octet-stream") { out ->
                        val sealed = BackupCipher.encrypting(out, key)
                        backup
                            .write(
                                sealed,
                                includePreviews,
                                clock.instant(),
                                appVersion(),
                                folders(),
                            ) { written, total ->
                                progress.value = BackupProgress(written, total)
                            }.also { sealed.close() }
                    }
                when (saved) {
                    is DownloadsWrite.Saved -> BackupResult.Saved(saved.path, saved.value)
                    is DownloadsWrite.Failed -> BackupResult.Failed(saved.reason, saved.cause)
                }
            } finally {
                progress.value = null
                writing.unlock()
            }
        }

    /**
     * Looks at a file the user picked to restore from, changing nothing: a choices
     * export is described ([Choices.inspect]; [Choices.import] merges it), a full backup
     * checked and described ([stage] restores it).
     */
    suspend fun inspect(file: Uri, passphrase: String? = null): RestoreFile =
        withContext(Dispatchers.IO) {
            read(file, resolver, { it }) { input ->
                when (val plain = keys.open(input, passphrase)) {
                    is BackupKeys.Plain.Shut -> {
                        plain.refusal
                    }

                    is BackupKeys.Plain.Open -> {
                        when (val peeked = FullBackup.peek(plain.stream)) {
                            FullBackup.Peeked.NotABackup -> {
                                choices.inspect(file, passphrase)
                            }

                            is FullBackup.Peeked.Backup -> {
                                RestoreFile.Backup(
                                    peeked.manifest,
                                    matching(peeked.manifest),
                                )
                            }

                            is FullBackup.Peeked.Invalid -> {
                                Refusal.Invalid(peeked.reason)
                            }
                        }
                    }
                }
            }
        }

    /**
     * How a backup's folders stand to this phone's: a phone with no library
     * yet has nothing to lose, so any backup matches it.
     */
    private fun matching(manifest: BackupManifest): FolderMatch {
        val ours = folders().map { it.kind to it.root }.toSet()
        val theirs = manifest.folders?.map { it.kind to it.root }?.toSet()
        return when {
            ours.isEmpty() || theirs == ours -> FolderMatch.Same
            theirs == null -> FolderMatch.Unknown
            else -> FolderMatch.Different
        }
    }

    /**
     * Extracts the full backup in [file] beside the live library, to replace it at the
     * next start of the app; until then nothing changes. A backup without previews is
     * staged with its records of them cleared, so they are downloaded again. The file is
     * read again: [inspect] described it, and it may have changed since.
     */
    suspend fun stage(file: Uri, passphrase: String? = null): StageResult =
        withContext(Dispatchers.IO) {
            val total = sizeOf(file)
            restoring.value = BackupProgress(0, total)
            try {
                read(file, resolver, { it }) { raw ->
                    // Counted as the file is read, so the user sees the restore move.
                    val input = Counting(raw) { read -> restoring.value = BackupProgress(read, total) }
                    stageFrom(input, passphrase)
                }
            } finally {
                restoring.value = null
            }
        }

    private fun stageFrom(input: InputStream, passphrase: String?): StageResult =
        when (val plain = keys.open(input, passphrase)) {
            is BackupKeys.Plain.Shut -> {
                plain.refusal
            }

            is BackupKeys.Plain.Open -> {
                when (val staged = staging.stage(plain.stream)) {
                    is RestoreStaging.Staged.Ready -> StageResult.Staged.also { plain.adopt() }
                    is RestoreStaging.Staged.Invalid -> Refusal.Invalid(staged.reason)
                }
            }
        }

    private fun sizeOf(file: Uri): Long =
        try {
            resolver.openAssetFileDescriptor(file, "r")?.use { it.length.coerceAtLeast(0) } ?: 0
        } catch (_: IOException) {
            0
        } catch (_: SecurityException) {
            0
        }

    private class Counting(input: InputStream, private val report: (Long) -> Unit) : FilterInputStream(input) {
        private var read = 0L
        private var reported = 0L

        override fun read(): Int = super.read().also { if (it >= 0) count(1) }

        override fun read(b: ByteArray, off: Int, len: Int): Int =
            super.read(b, off, len).also {
                if (it >
                    0
                ) {
                    count(it.toLong())
                }
            }

        private fun count(n: Long) {
            read += n
            if (read - reported >= REPORT_EVERY) {
                reported = read
                report(read)
            }
        }

        private companion object {
            const val REPORT_EVERY = 1L shl 20
        }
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
        val driver = AndroidSqliteDriver(CatalogSchema, context, catalog.path)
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
                val catalogDriver = AndroidSqliteDriver(CatalogSchema, context, catalog.path)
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

/** About what each kind of backup writes; see [Backups.sizes]. */
data class BackupSizes(val library: Long, val withPreviews: Long, val choices: Long)

/** Input bytes copied of [total]; [total] is 0 while the databases are still being copied. */
data class BackupProgress(val written: Long, val total: Long)

sealed interface BackupResult {
    data class Saved(val path: String, val manifest: BackupManifest) : BackupResult

    /** No passphrase is set yet: backups are always encrypted. */
    data object NeedsPassphrase : BackupResult

    data class Failed(val reason: String, val cause: Cause) : BackupResult
}

/**
 * Why a picked file was refused, with nothing changed; the same answer to [Backups.inspect],
 * [Backups.stage] and [Choices.import].
 */
sealed interface Refusal :
    RestoreFile,
    StageResult,
    ImportResult {
    /** Not a file this app restores, or a damaged one. */
    data class Invalid(val reason: String) : Refusal

    data class Unreadable(val reason: String, val cause: Cause = Cause.Unreadable) : Refusal

    data object Locked : Refusal

    data object WrongPassphrase : Refusal
}

/** How a backup's library folders stand to this phone's. */
enum class FolderMatch {
    /** The same folders, or a phone with none yet. */
    Same,

    Different,

    /**
     * The backup doesn't name its folders (older backups).
     *
     * Deprecated: only backups made before folders were named.
     */
    Unknown,
}

sealed interface RestoreFile {
    /** A choices export marking [marks] items and naming [albums] albums; nothing merged yet. */
    data class Choices(val marks: Int, val albums: Int) : RestoreFile

    /** A full backup this app can restore; nothing changed yet. */
    data class Backup(val manifest: BackupManifest, val folders: FolderMatch) : RestoreFile
}

/** What [Backups.stage] did, or [Refusal]. */
sealed interface StageResult {
    /** Applied at the next start of the app. */
    data object Staged : StageResult
}

internal inline fun <R> read(
    file: Uri,
    resolver: ContentResolver,
    refused: (Refusal) -> R,
    use: (InputStream) -> R,
): R =
    try {
        resolver.openInputStream(file)?.use(use) ?: refused(Refusal.Unreadable("The file could not be opened"))
    } catch (e: IOException) {
        refused(Refusal.Unreadable(e.message ?: "The file could not be read", e.ownerCause()))
    } catch (e: SecurityException) {
        refused(Refusal.Unreadable(e.message ?: "No access to the file"))
    }
