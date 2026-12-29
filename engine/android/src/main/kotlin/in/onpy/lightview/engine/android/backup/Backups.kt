// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.backup

import android.content.ContentResolver
import android.net.Uri
import android.os.Build
import `in`.onpy.lightview.engine.android.media.DownloadsWrite
import `in`.onpy.lightview.engine.android.media.fileStamp
import `in`.onpy.lightview.engine.android.media.refusal
import `in`.onpy.lightview.engine.android.media.saveToDownloads
import `in`.onpy.lightview.engine.android.notices.Milestones
import `in`.onpy.lightview.engine.backup.file.BackupFile
import `in`.onpy.lightview.engine.backup.file.BackupLevel
import `in`.onpy.lightview.engine.backup.file.BackupManifest
import `in`.onpy.lightview.engine.backup.file.BackupRefusal
import `in`.onpy.lightview.engine.backup.keys.Passphrase
import `in`.onpy.lightview.engine.data.choices.MergeReport
import `in`.onpy.lightview.engine.source.Cause
import `in`.onpy.lightview.engine.source.ownerCause
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.time.Clock

class Backups internal constructor(
    val file: BackupFile,
    private val resolver: ContentResolver,
    private val clock: Clock,
    private val appVersion: String,
    private val finished: Milestones,
    private val io: CoroutineDispatcher,
) {
    private val exporting = Mutex()
    private val exportProgress = MutableStateFlow<BackupProgress?>(null)
    private val restoring = MutableStateFlow<BackupProgress?>(null)

    val progress: StateFlow<BackupProgress?> = exportProgress.asStateFlow()

    val restoreProgress: StateFlow<BackupProgress?> = restoring.asStateFlow()

    @Volatile private var stopped = false

    /** Stops the export under way at its next photo; what it wrote goes. */
    fun cancelExport() {
        stopped = true
    }

    suspend fun export(level: BackupLevel, encrypt: Boolean): BackupResult =
        withContext(io) {
            val writing = file.writing(encrypt) ?: return@withContext BackupResult.NeedsPassphrase
            if (!exporting.tryLock()) {
                return@withContext BackupResult.Failed(
                    "A backup is already being made",
                    Cause.Unknown,
                )
            }
            try {
                stopped = false
                exportProgress.value = BackupProgress(0, 0)
                write(level, writing)
            } finally {
                exportProgress.value = null
                exporting.unlock()
            }
        }

    private fun write(level: BackupLevel, writing: BackupFile.Writing): BackupResult {
        val name = "lightview-backup-${clock.fileStamp()}.lvbackup"
        val saved =
            resolver.saveToDownloads(name, "application/octet-stream") { out ->
                writing.write(out, level, appVersion, Build.MODEL.orEmpty()) { done, total ->
                    if (stopped) throw IOException("The export was cancelled")
                    exportProgress.value = BackupProgress(done.toLong(), total.toLong())
                }
            }
        return when (saved) {
            is DownloadsWrite.Saved -> {
                finished.exported(saved.path, saved.uri, saved.bytes)
                BackupResult.Saved(saved.path, saved.value)
            }

            is DownloadsWrite.Failed -> {
                if (stopped) BackupResult.Cancelled else BackupResult.Failed(saved.reason, saved.cause)
            }
        }
    }

    suspend fun inspect(uri: Uri, passphrase: Passphrase? = null): RestoreFile =
        withContext(io) {
            read(uri, resolver, { it }) { input ->
                when (val inspected = file.inspect(input, passphrase)) {
                    is BackupFile.Inspected.Backup -> RestoreFile.Backup(inspected.manifest)
                    is BackupFile.Refused -> refusalOf(inspected)
                }
            }
        }

    /** The file is read again, as it may have changed since [inspect]. */
    suspend fun restore(uri: Uri, passphrase: Passphrase? = null): RestoreResult =
        withContext(io) {
            val total = sizeOf(uri)
            restoring.value = BackupProgress(0, total)
            try {
                merge(uri, passphrase, total)
            } finally {
                restoring.value = null
            }
        }

    private fun merge(uri: Uri, passphrase: Passphrase?, total: Long): RestoreResult =
        read(uri, resolver, { it }) { raw ->
            val input = Counting(raw) { read -> restoring.value = BackupProgress(read, total) }
            when (val restored = file.restore(input, passphrase)) {
                is BackupFile.Restored.Merged -> {
                    finished.restoredFromFile()
                    RestoreResult.Restored(restored.choices, restored.contents, restored.skipped)
                }

                is BackupFile.Refused -> {
                    refusalOf(restored)
                }
            }
        }

    private fun refusalOf(refused: BackupFile.Refused): Refusal =
        when (refused) {
            is BackupFile.Refused.Invalid -> Refusal.Invalid(refused.refusal)
            BackupFile.Refused.Locked -> Refusal.Locked
            BackupFile.Refused.WrongPassphrase -> Refusal.WrongPassphrase
        }

    private fun sizeOf(uri: Uri): Long =
        try {
            resolver.openAssetFileDescriptor(uri, "r")?.use { it.length.coerceAtLeast(0) } ?: 0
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

    data object Cancelled : BackupResult

    data class Failed(val reason: String, val cause: Cause) : BackupResult
}

sealed interface Refusal :
    RestoreFile,
    RestoreResult {
    data class Invalid(val refusal: BackupRefusal) : Refusal

    data class Unreadable(val reason: String, val cause: Cause = Cause.Unreadable) : Refusal

    data object Locked : Refusal

    data object WrongPassphrase : Refusal
}

sealed interface RestoreFile {
    data class Backup(val manifest: BackupManifest) : RestoreFile
}

sealed interface RestoreResult {
    data class Restored(val choices: MergeReport, val contents: Int, val skipped: Int) : RestoreResult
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
