// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.content.ContentResolver
import android.net.Uri
import android.os.Build
import `in`.onpy.lightview.engine.backup.BackupCipher
import `in`.onpy.lightview.engine.backup.BackupKey
import `in`.onpy.lightview.engine.backup.BackupLevel
import `in`.onpy.lightview.engine.backup.BackupManifest
import `in`.onpy.lightview.engine.backup.LibraryBackup
import `in`.onpy.lightview.engine.backup.Passphrase
import `in`.onpy.lightview.engine.source.Cause
import `in`.onpy.lightview.engine.user.UserData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.time.Clock

/**
 * Backups of the library to a file ([LibraryBackup]) and restoring
 * them, by merging.
 *
 * A backup is written only to `Downloads/Light View/`, through MediaStore, encrypted with
 * the user's passphrase unless they choose otherwise; a restore reads the file the user
 * picked, once. Neither touches the cloud source, and neither carries the crypt config or
 * the Drive sign-in.
 *
 * @param appVersion this app's version, named in each backup.
 */
class Backups internal constructor(
    private val backup: LibraryBackup,
    private val keys: BackupKeys,
    private val resolver: ContentResolver,
    private val clock: Clock,
    private val appVersion: String,
    /** Holds the app in the foreground while a backup or restore runs. */
    private val tasks: OwnerTasks,
    /** Told after the passphrase changes, so Drive's keyring is wrapped again. */
    private val passphraseChanged: () -> Unit = {},
) {
    private val writing = Mutex()
    private val writingProgress = MutableStateFlow<BackupProgress?>(null)
    private val restoring = MutableStateFlow<BackupProgress?>(null)

    fun newPassphrase(): Passphrase = keys.newPassphrase()

    fun hasPassphrase(): Boolean = keys.hasPassphrase()

    /**
     * Makes [passphrase] the backup passphrase: kept with its key, and Drive's keyring
     * wrapped with it when sync is on. Backup files made before still need the old one.
     */
    suspend fun setPassphrase(passphrase: Passphrase) {
        keys.setPassphrase(passphrase)
        passphraseChanged()
    }

    /** The backup passphrase, to show the user after their screen lock; null when this phone doesn't know it. */
    fun passphrase(): PassphraseRead = keys.passphrase()

    fun passphraseKnown(): Boolean = keys.passphraseKnown()

    /** Where backups are saved, as the user finds it in Files. */
    val folder: String get() = DOWNLOADS_FOLDER

    suspend fun sizes(): Map<BackupLevel, Long> = withContext(Dispatchers.IO) { backup.sizes() }

    val progress: StateFlow<BackupProgress?> = writingProgress.asStateFlow()

    val restoreProgress: StateFlow<BackupProgress?> = restoring.asStateFlow()

    suspend fun export(level: BackupLevel, encrypt: Boolean): BackupResult =
        withContext(Dispatchers.IO) {
            val key = if (encrypt) keys.kept() ?: return@withContext BackupResult.NeedsPassphrase else null
            if (!writing.tryLock()) {
                return@withContext BackupResult.Failed(
                    "A backup is already being made",
                    Cause.Unknown,
                )
            }
            try {
                writingProgress.value = BackupProgress(0, 0)
                tasks.during("Backing up your library", progress, ::counted) { write(level, key) }
            } finally {
                writingProgress.value = null
                writing.unlock()
            }
        }

    private fun write(level: BackupLevel, key: BackupKey?): BackupResult {
        val name = "lightview-backup-${clock.fileStamp()}.lvbackup"
        val saved =
            resolver.saveToDownloads(name, "application/octet-stream") { out ->
                val sink = key?.let { BackupCipher.encrypting(out, it) } ?: out
                backup
                    .write(sink, level, appVersion, Build.MODEL.orEmpty()) { done, total ->
                        writingProgress.value = BackupProgress(done.toLong(), total.toLong())
                    }.also { if (key != null) sink.close() }
            }
        return when (saved) {
            is DownloadsWrite.Saved -> BackupResult.Saved(saved.path, saved.value)
            is DownloadsWrite.Failed -> BackupResult.Failed(saved.reason, saved.cause)
        }
    }

    suspend fun inspect(file: Uri, passphrase: Passphrase? = null): RestoreFile =
        withContext(Dispatchers.IO) {
            read(file, resolver, { it }) { input ->
                when (val plain = keys.open(input, passphrase)) {
                    is BackupKeys.Plain.Shut -> {
                        plain.refusal
                    }

                    is BackupKeys.Plain.Open -> {
                        when (val inspected = backup.inspect(plain.stream)) {
                            is LibraryBackup.Inspected.Backup -> RestoreFile.Backup(inspected.manifest)
                            is LibraryBackup.Inspected.Invalid -> Refusal.Invalid(inspected.reason)
                        }
                    }
                }
            }
        }

    /** The file is read again, as it may have changed since [inspect]. */
    suspend fun restore(file: Uri, passphrase: Passphrase? = null): RestoreResult =
        withContext(Dispatchers.IO) {
            val total = sizeOf(file)
            restoring.value = BackupProgress(0, total)
            try {
                tasks.during("Restoring your library", restoreProgress, ::percent) { merge(file, passphrase, total) }
            } finally {
                restoring.value = null
            }
        }

    private fun merge(file: Uri, passphrase: Passphrase?, total: Long): RestoreResult =
        read(file, resolver, { it }) { raw ->
            val input = Counting(raw) { read -> restoring.value = BackupProgress(read, total) }
            when (val plain = keys.open(input, passphrase)) {
                is BackupKeys.Plain.Shut -> {
                    plain.refusal
                }

                is BackupKeys.Plain.Open -> {
                    when (val restored = backup.restore(plain.stream)) {
                        is LibraryBackup.Restored.Merged -> {
                            plain.adopt()
                            RestoreResult.Restored(restored.choices, restored.contents, restored.skipped)
                        }

                        is LibraryBackup.Restored.Invalid -> {
                            Refusal.Invalid(restored.reason)
                        }
                    }
                }
            }
        }

    /** A backup's notification line: contents written, of all. */
    private fun counted(progress: BackupProgress): String = "${progress.done} of ${progress.total}"

    /** A restore's notification line: how much of the file is read, when its size is known. */
    private fun percent(progress: BackupProgress): String =
        if (progress.total > 0) "${progress.done * 100 / progress.total}%" else ""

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
}

data class BackupProgress(val done: Long, val total: Long)

sealed interface BackupResult {
    data class Saved(val path: String, val manifest: BackupManifest) : BackupResult

    data object NeedsPassphrase : BackupResult

    data class Failed(val reason: String, val cause: Cause) : BackupResult
}

sealed interface Refusal :
    RestoreFile,
    RestoreResult {
    /** Not a backup this app restores (made by a newer or a much older app, say), or a damaged one: [reason] says. */
    data class Invalid(val reason: String) : Refusal

    data class Unreadable(val reason: String, val cause: Cause = Cause.Unreadable) : Refusal

    data object Locked : Refusal

    data object WrongPassphrase : Refusal
}

sealed interface RestoreFile {
    data class Backup(val manifest: BackupManifest) : RestoreFile
}

sealed interface RestoreResult {
    data class Restored(val choices: UserData.MergeReport, val contents: Int, val skipped: Int) : RestoreResult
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
