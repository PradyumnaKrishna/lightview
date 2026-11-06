// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.host

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import `in`.onpy.lightview.engine.android.BackupResult
import `in`.onpy.lightview.engine.android.ExportResult
import `in`.onpy.lightview.engine.android.FolderMatch
import `in`.onpy.lightview.engine.android.ImportResult
import `in`.onpy.lightview.engine.android.LightViewEngine
import `in`.onpy.lightview.engine.android.Refusal
import `in`.onpy.lightview.engine.android.RestoreFile
import `in`.onpy.lightview.engine.android.StageResult
import `in`.onpy.lightview.engine.source.Cause
import `in`.onpy.lightview.host.backup.BackupApi
import `in`.onpy.lightview.host.backup.BackupEndMessage
import `in`.onpy.lightview.host.backup.BackupFailedMessage
import `in`.onpy.lightview.host.backup.BackupKindMessage
import `in`.onpy.lightview.host.backup.BackupNeedsPassphraseMessage
import `in`.onpy.lightview.host.backup.BackupProgressMessage
import `in`.onpy.lightview.host.backup.BackupSavedMessage
import `in`.onpy.lightview.host.backup.BackupSizesMessage
import `in`.onpy.lightview.host.backup.CauseMessage
import `in`.onpy.lightview.host.backup.ChoicesFileMessage
import `in`.onpy.lightview.host.backup.FolderMatchMessage
import `in`.onpy.lightview.host.backup.FullBackupMessage
import `in`.onpy.lightview.host.backup.ImportMessage
import `in`.onpy.lightview.host.backup.ImportRefusedMessage
import `in`.onpy.lightview.host.backup.ImportedMessage
import `in`.onpy.lightview.host.backup.LockedFileMessage
import `in`.onpy.lightview.host.backup.PickedFileMessage
import `in`.onpy.lightview.host.backup.RestoreFileMessage
import `in`.onpy.lightview.host.backup.StageMessage
import `in`.onpy.lightview.host.backup.StageRefusedMessage
import `in`.onpy.lightview.host.backup.StagedMessage
import `in`.onpy.lightview.host.backup.UnusableFileMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Backups, choices files and restoring over contract v2. */
internal class BackupHost(
    private val engine: () -> LightViewEngine,
    private val requests: ActivityRequests,
    private val resolver: ContentResolver,
) : BackupApi {
    override fun backupFolder(): String = engine().backups.folder

    override suspend fun hasPassphrase(): Boolean = withContext(Dispatchers.IO) { engine().backups.hasPassphrase() }

    override fun newPassphrase(): String = engine().backups.newPassphrase()

    override suspend fun setPassphrase(passphrase: String) = engine().backups.setPassphrase(passphrase)

    override suspend fun backupSizes(): BackupSizesMessage =
        engine().backups.sizes().let { BackupSizesMessage(it.library, it.withPreviews, it.choices) }

    override suspend fun backUp(kind: BackupKindMessage): BackupEndMessage =
        when (kind) {
            BackupKindMessage.CHOICES -> {
                when (val exported = engine().choices.export()) {
                    is ExportResult.Saved -> BackupSavedMessage(exported.path)
                    ExportResult.NeedsPassphrase -> BackupNeedsPassphraseMessage()
                    is ExportResult.Failed -> BackupFailedMessage(exported.cause.toMessage())
                }
            }

            BackupKindMessage.LIBRARY, BackupKindMessage.LIBRARY_AND_PREVIEWS -> {
                when (
                    val saved =
                        engine().backups.export(
                            includePreviews =
                                kind == BackupKindMessage.LIBRARY_AND_PREVIEWS,
                        )
                ) {
                    is BackupResult.Saved -> BackupSavedMessage(saved.path)
                    BackupResult.NeedsPassphrase -> BackupNeedsPassphraseMessage()
                    is BackupResult.Failed -> BackupFailedMessage(saved.cause.toMessage())
                }
            }
        }

    override fun restoreProgress(): BackupProgressMessage? =
        engine().backups.restoreProgress()?.let { BackupProgressMessage(it.written, it.total) }

    override fun backupProgress(): BackupProgressMessage? =
        engine().backups.progress()?.let { BackupProgressMessage(it.written, it.total) }

    override suspend fun pickRestoreFile(): PickedFileMessage? {
        val uri = requests.document("*/*") ?: return null
        val name =
            withContext(Dispatchers.IO) {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                }
            }
        return PickedFileMessage(uri.toString(), name ?: uri.lastPathSegment.orEmpty())
    }

    override suspend fun inspect(uri: String, passphrase: String?): RestoreFileMessage =
        when (val file = engine().backups.inspect(Uri.parse(uri), passphrase)) {
            is Refusal -> {
                file.toMessage()
            }

            is RestoreFile.Choices -> {
                ChoicesFileMessage(file.marks.toLong(), file.albums.toLong())
            }

            is RestoreFile.Backup -> {
                FullBackupMessage(
                    made = file.manifest.createdAt.toEpochMilli(),
                    bytes = file.manifest.bytes,
                    withPreviews = file.manifest.includesPreviews,
                    folders =
                        file.manifest.folders
                            .orEmpty()
                            .map { it.name },
                    match =
                        when (file.folders) {
                            FolderMatch.Same -> FolderMatchMessage.SAME
                            FolderMatch.Different -> FolderMatchMessage.DIFFERENT
                            FolderMatch.Unknown -> FolderMatchMessage.UNKNOWN
                        },
                    fromPreviousApp = file.manifest.fromPreviousApp,
                )
            }
        }

    override suspend fun importChoices(uri: String, passphrase: String?): ImportMessage =
        when (val imported = engine().choices.import(Uri.parse(uri), passphrase)) {
            is Refusal -> {
                ImportRefusedMessage(imported.toMessage())
            }

            is ImportResult.Imported -> {
                ImportedMessage(
                    marks = imported.report.marksAdded.toLong(),
                    albums = imported.report.albumsAdded.toLong(),
                    inLibrary = imported.report.matched.toLong(),
                    waiting = imported.report.waiting.toLong(),
                    skipped = (imported.skipped + imported.report.skipped).toLong(),
                )
            }
        }

    override suspend fun stageRestore(uri: String, passphrase: String?): StageMessage =
        when (val staged = engine().backups.stage(Uri.parse(uri), passphrase)) {
            is Refusal -> StageRefusedMessage(staged.toMessage())
            StageResult.Staged -> StagedMessage()
        }

    private fun Refusal.toMessage(): RestoreFileMessage =
        when (this) {
            Refusal.Locked -> LockedFileMessage(wrong = false)
            Refusal.WrongPassphrase -> LockedFileMessage(wrong = true)
            is Refusal.Invalid -> UnusableFileMessage(damaged = true, CauseMessage.UNREADABLE)
            is Refusal.Unreadable -> UnusableFileMessage(damaged = false, cause.toMessage())
        }

    // A translation only: core judges causes, and Pigeon files can't share the enum.
    private fun Cause.toMessage() =
        when (this) {
            Cause.Offline -> CauseMessage.OFFLINE
            Cause.SignedOut -> CauseMessage.SIGNED_OUT
            Cause.NoPermission -> CauseMessage.NO_PERMISSION
            Cause.NoSpace -> CauseMessage.NO_SPACE
            Cause.Unreadable -> CauseMessage.UNREADABLE
            Cause.Unknown -> CauseMessage.UNKNOWN
        }
}
