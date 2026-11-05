// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.content.ContentResolver
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.net.Uri
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import `in`.onpy.lightview.engine.backup.BackupCipher
import `in`.onpy.lightview.engine.backup.BackupKey
import `in`.onpy.lightview.engine.backup.BackupManifest
import `in`.onpy.lightview.engine.backup.FullBackup
import `in`.onpy.lightview.engine.backup.RestoreStaging
import `in`.onpy.lightview.engine.backup.forgetDeviceState
import `in`.onpy.lightview.engine.backup.forgetMasterFiles
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.openCatalog
import `in`.onpy.lightview.engine.catalog.openKept
import `in`.onpy.lightview.engine.io.LocalFiles
import `in`.onpy.lightview.engine.io.readBytesUpTo
import `in`.onpy.lightview.engine.kept.db.KeptDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.time.Clock
import java.util.Base64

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
    private val resolver: ContentResolver,
    private val clock: Clock,
) {
    private val writing = Mutex()

    /** The user's backup key, kept under the Keystore once the passphrase is set. */
    private val keyStore = SecretStore(File(context.noBackupFilesDir, "backup.key.enc"))
    private val progress = MutableStateFlow<BackupProgress?>(null)
    private val staging = restoreStaging(context, files)

    /** A new passphrase to show the user once, in groups of five digits. */
    fun newPassphrase(): String = BackupKey.newPassphrase()

    /** Whether backups can be made: the user set their passphrase. */
    fun hasPassphrase(): Boolean = keyStore.load() != null

    /** Keeps the key for [passphrase]; later backups need no prompt. */
    suspend fun setPassphrase(passphrase: String) =
        withContext(Dispatchers.Default) { keep(BackupKey.derive(passphrase)) }

    private fun keep(key: BackupKey) = keyStore.save(Base64.getEncoder().encodeToString(key.encode()))

    private fun keptKey(): BackupKey? = keyStore.load()?.let { BackupKey.decode(Base64.getDecoder().decode(it)) }

    /** How far the backup being written is; null when none is. */
    fun progress(): BackupProgress? = progress.value

    /**
     * Writes a full backup, encrypted with the user's key, to
     * `Downloads/Light View/lightview-backup-<local time>.lvbackup`: the three databases,
     * every thumbnail and, when [includePreviews], every kept preview. The engine keeps
     * working meanwhile. A failed backup leaves no file.
     */
    suspend fun export(includePreviews: Boolean): BackupResult =
        withContext(Dispatchers.IO) {
            val key = keptKey() ?: return@withContext BackupResult.NeedsPassphrase
            if (!writing.tryLock()) return@withContext BackupResult.Failed("A backup is already being made")
            try {
                progress.value = BackupProgress(0, 0)
                val backup = FullBackup(files, ::snapshot, ::forgetDeviceStateIn)
                val name = "lightview-backup-${clock.fileStamp()}.lvbackup"
                val saved =
                    resolver.saveToDownloads(name, "application/octet-stream") { out ->
                        val sealed = BackupCipher.encrypting(out, key)
                        backup
                            .write(sealed, includePreviews, clock.instant(), appVersion()) { written, total ->
                                progress.value = BackupProgress(written, total)
                            }.also { sealed.close() }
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
    suspend fun open(file: Uri, passphrase: String? = null): RestoreFile =
        withContext(Dispatchers.IO) {
            val peeked =
                read(file) { input ->
                    when (val plain = plain(input, passphrase)) {
                        is Plain.Open -> FullBackup.peek(plain.stream)
                        else -> plain
                    }
                }.let {
                    when (it) {
                        is Read.Done -> it.value
                        is Read.Failed -> return@withContext RestoreFile.Unreadable(it.reason)
                    }
                }
            when (peeked) {
                Plain.Locked -> RestoreFile.Locked
                Plain.WrongPassphrase -> RestoreFile.WrongPassphrase
                Plain.Damaged -> RestoreFile.Invalid("The backup is damaged")
                FullBackup.Peeked.NotABackup -> RestoreFile.Choices(choices.import(file))
                is FullBackup.Peeked.Backup -> RestoreFile.Backup(peeked.manifest)
                is FullBackup.Peeked.Invalid -> RestoreFile.Invalid(peeked.reason)
                else -> error("Unexpected $peeked")
            }
        }

    /**
     * Extracts the full backup in [file] beside the live library, to replace it at the
     * next start of the app; until then nothing changes. A backup without previews is
     * staged with its records of them cleared, so they are downloaded again.
     */
    suspend fun stage(file: Uri, passphrase: String? = null): StageResult =
        withContext(Dispatchers.IO) {
            val read =
                read(file) { input ->
                    when (val plain = plain(input, passphrase)) {
                        is Plain.Open -> {
                            staging
                                .stage(
                                    plain.stream,
                                ).also { if (it is RestoreStaging.Staged.Ready) plain.adopt() }
                        }

                        else -> {
                            plain
                        }
                    }
                }
            when (read) {
                is Read.Failed -> {
                    StageResult.Failed(read.reason)
                }

                is Read.Done -> {
                    when (val staged = read.value) {
                        is RestoreStaging.Staged.Ready -> StageResult.Staged
                        is RestoreStaging.Staged.Invalid -> StageResult.Invalid(staged.reason)
                        Plain.Locked -> StageResult.Locked
                        Plain.WrongPassphrase -> StageResult.WrongPassphrase
                        else -> StageResult.Invalid("The backup is damaged")
                    }
                }
            }
        }

    /** A picked file, decrypted when it is an encrypted backup; a plain one read as it is. */
    private sealed interface Plain {
        /** [adopt] keeps the key a passphrase gave, once the restore is staged. */
        class Open(val stream: InputStream, val adopt: () -> Unit = {}) : Plain

        /** Encrypted with a key this phone doesn't keep: the user's passphrase is needed. */
        data object Locked : Plain

        data object WrongPassphrase : Plain

        data object Damaged : Plain
    }

    private fun plain(input: InputStream, passphrase: String?): Plain {
        val buffered = input.buffered()
        buffered.mark(MAGIC_BYTES)
        val head = buffered.readBytesUpTo(MAGIC_BYTES)
        buffered.reset()
        if (!BackupCipher.isEncrypted(head)) return Plain.Open(buffered)
        val kept = keptKey()
        var derived: BackupKey? = null
        val opened =
            BackupCipher.open(buffered) { salt, logN ->
                if (kept != null && kept.salt.contentEquals(salt) && kept.logN == logN) {
                    kept
                } else {
                    passphrase?.let { BackupKey.derive(it, salt, logN) }.also { derived = it }
                }
            }
        return when (opened) {
            // A restore's key is kept only when this phone keeps none: never swapped silently.
            is BackupCipher.Opened.Open -> Plain.Open(opened.stream) { if (kept == null) derived?.let(::keep) }

            BackupCipher.Opened.Locked -> Plain.Locked

            BackupCipher.Opened.WrongPassphrase -> Plain.WrongPassphrase

            BackupCipher.Opened.Damaged -> Plain.Damaged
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

    /** No passphrase is set yet: backups are always encrypted. */
    data object NeedsPassphrase : BackupResult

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

    /** An encrypted backup this phone has no key for: ask for the passphrase. */
    data object Locked : RestoreFile

    data object WrongPassphrase : RestoreFile
}

sealed interface StageResult {
    /** Applied at the next start of the app. */
    data object Staged : StageResult

    data class Invalid(val reason: String) : StageResult

    /** The file could not be read, or the phone has no room to extract it. */
    data class Failed(val reason: String) : StageResult

    data object Locked : StageResult

    data object WrongPassphrase : StageResult
}

private const val MAGIC_BYTES = 8
