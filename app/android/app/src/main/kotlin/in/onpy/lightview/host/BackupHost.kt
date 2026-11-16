// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.host

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import `in`.onpy.lightview.engine.android.BackupProgress
import `in`.onpy.lightview.engine.android.BackupResult
import `in`.onpy.lightview.engine.android.LightViewEngine
import `in`.onpy.lightview.engine.android.PassphraseRead
import `in`.onpy.lightview.engine.android.Refusal
import `in`.onpy.lightview.engine.android.RestoreFile
import `in`.onpy.lightview.engine.android.RestoreResult
import `in`.onpy.lightview.engine.backup.BackupLevel
import `in`.onpy.lightview.engine.backup.BackupRefusal
import `in`.onpy.lightview.engine.backup.Passphrase
import `in`.onpy.lightview.engine.source.Cause
import `in`.onpy.lightview.host.backup.BackupApi
import `in`.onpy.lightview.host.backup.BackupEndMessage
import `in`.onpy.lightview.host.backup.BackupFailedMessage
import `in`.onpy.lightview.host.backup.BackupFileMessage
import `in`.onpy.lightview.host.backup.BackupLevelMessage
import `in`.onpy.lightview.host.backup.BackupNeedsPassphraseMessage
import `in`.onpy.lightview.host.backup.BackupProgressMessage
import `in`.onpy.lightview.host.backup.BackupProgressStreamHandler
import `in`.onpy.lightview.host.backup.BackupRefusalMessage
import `in`.onpy.lightview.host.backup.BackupSavedMessage
import `in`.onpy.lightview.host.backup.BackupSizesMessage
import `in`.onpy.lightview.host.backup.CauseMessage
import `in`.onpy.lightview.host.backup.LockedFileMessage
import `in`.onpy.lightview.host.backup.PassphraseLockedMessage
import `in`.onpy.lightview.host.backup.PassphraseReadMessage
import `in`.onpy.lightview.host.backup.PassphraseShownMessage
import `in`.onpy.lightview.host.backup.PassphraseUnknownMessage
import `in`.onpy.lightview.host.backup.PickedFileMessage
import `in`.onpy.lightview.host.backup.PigeonEventSink
import `in`.onpy.lightview.host.backup.RefusedFileMessage
import `in`.onpy.lightview.host.backup.RestoreFileMessage
import `in`.onpy.lightview.host.backup.RestoreMessage
import `in`.onpy.lightview.host.backup.RestoreProgressStreamHandler
import `in`.onpy.lightview.host.backup.RestoreRefusedMessage
import `in`.onpy.lightview.host.backup.RestoredMessage
import `in`.onpy.lightview.host.backup.UnreadableFileMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** Backups and restoring them over contract v2. */
internal class BackupHost(
    private val engine: () -> LightViewEngine,
    private val requests: ActivityRequests,
    private val resolver: ContentResolver,
) : BackupApi {
    override suspend fun backupFolder(): String = io { engine().backups.folder }

    override suspend fun hasPassphrase(): Boolean = withContext(Dispatchers.IO) { engine().backups.hasPassphrase() }

    override suspend fun newPassphrase(): String = io { engine().backups.newPassphrase().text }

    override suspend fun setPassphrase(): Boolean =
        io {
            engine().backups.run {
                setPassphrase()
                passphraseKnown()
            }
        }

    override suspend fun passphraseKnown(): Boolean = withContext(Dispatchers.IO) { engine().backups.passphraseKnown() }

    override suspend fun passphrase(): PassphraseReadMessage =
        withContext(Dispatchers.IO) {
            when (val read = engine().backups.passphrase()) {
                is PassphraseRead.Known -> PassphraseShownMessage(read.passphrase.text)
                PassphraseRead.Locked -> PassphraseLockedMessage()
                PassphraseRead.Unknown -> PassphraseUnknownMessage()
            }
        }

    override suspend fun backupSizes(): BackupSizesMessage =
        io { engine().backups.sizes() }.let {
            BackupSizesMessage(
                it.getValue(BackupLevel.Data),
                it.getValue(BackupLevel.Details),
                it.getValue(BackupLevel.Complete),
            )
        }

    override suspend fun backUp(level: BackupLevelMessage, encrypt: Boolean): BackupEndMessage =
        when (val saved = io { engine().backups.export(level.toLevel(), encrypt) }) {
            is BackupResult.Saved -> BackupSavedMessage(saved.path)
            BackupResult.NeedsPassphrase -> BackupNeedsPassphraseMessage()
            is BackupResult.Failed -> BackupFailedMessage(saved.cause.toMessage())
        }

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
        when (val file = typed(passphrase)?.let { io { engine().backups.inspect(Uri.parse(uri), it.passphrase) } }) {
            null -> {
                LockedFileMessage(wrong = true)
            }

            is Refusal -> {
                file.toMessage()
            }

            is RestoreFile.Backup -> {
                val m = file.manifest
                BackupFileMessage(
                    made = m.createdAt.toEpochMilli(),
                    bytes = m.bytes,
                    level =
                        when (m.level) {
                            BackupLevel.Data -> BackupLevelMessage.DATA
                            BackupLevel.Details -> BackupLevelMessage.DETAILS
                            BackupLevel.Complete -> BackupLevelMessage.COMPLETE
                        },
                    device = m.device,
                    appVersion = m.appVersion,
                    folders = m.folders.map { it.name },
                    choices = m.counts.ops.toLong(),
                    contents = m.counts.contents.toLong(),
                )
            }
        }

    override suspend fun restore(uri: String, passphrase: String?): RestoreMessage =
        when (
            val restored =
                typed(
                    passphrase,
                )?.let { io { engine().backups.restore(Uri.parse(uri), it.passphrase) } }
        ) {
            null -> {
                RestoreRefusedMessage(LockedFileMessage(wrong = true))
            }

            is Refusal -> {
                RestoreRefusedMessage(restored.toMessage())
            }

            is RestoreResult.Restored -> {
                RestoredMessage(
                    marks = restored.choices.marksAdded.toLong(),
                    albums = restored.choices.albumsAdded.toLong(),
                    inLibrary = restored.choices.matched.toLong(),
                    waiting = restored.choices.waiting.toLong(),
                    contents = restored.contents.toLong(),
                    skipped = (restored.skipped + restored.choices.skipped).toLong(),
                )
            }
        }

    private fun BackupLevelMessage.toLevel() =
        when (this) {
            BackupLevelMessage.DATA -> BackupLevel.Data
            BackupLevelMessage.DETAILS -> BackupLevel.Details
            BackupLevelMessage.COMPLETE -> BackupLevel.Complete
        }

    private fun Refusal.toMessage(): RestoreFileMessage =
        when (this) {
            Refusal.Locked -> {
                LockedFileMessage(wrong = false)
            }

            Refusal.WrongPassphrase -> {
                LockedFileMessage(wrong = true)
            }

            is Refusal.Invalid -> {
                RefusedFileMessage(
                    when (refusal) {
                        BackupRefusal.NotABackup -> BackupRefusalMessage.NOT_ABACKUP
                        BackupRefusal.MadeByNewer -> BackupRefusalMessage.MADE_BY_NEWER
                        BackupRefusal.MadeBefore050 -> BackupRefusalMessage.MADE_BEFORE050
                        BackupRefusal.Damaged -> BackupRefusalMessage.DAMAGED
                        BackupRefusal.Incomplete -> BackupRefusalMessage.INCOMPLETE
                    },
                )
            }

            is Refusal.Unreadable -> {
                UnreadableFileMessage(cause.toMessage())
            }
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

/** The backup being written, pushed as it moves; nothing while none is. */
internal class BackupProgressHost(scope: CoroutineScope, private val engine: () -> LightViewEngine) :
    BackupProgressStreamHandler() {
    private val streaming = Streaming(scope)

    override fun onListen(p0: Any?, sink: PigeonEventSink<BackupProgressMessage>) =
        streaming.start({ engine().backups.progress.toMessages() }, sink::success) {
            sink.error("engine", it.message, null)
        }

    override fun onCancel(p0: Any?) = streaming.stop()
}

/** The restore being merged, pushed as the file is read; nothing while none is. */
internal class RestoreProgressHost(scope: CoroutineScope, private val engine: () -> LightViewEngine) :
    RestoreProgressStreamHandler() {
    private val streaming = Streaming(scope)

    override fun onListen(p0: Any?, sink: PigeonEventSink<BackupProgressMessage>) =
        streaming.start({ engine().backups.restoreProgress.toMessages() }, sink::success) {
            sink.error("engine", it.message, null)
        }

    override fun onCancel(p0: Any?) = streaming.stop()
}

// A backup reports each thumbnail it copies: paced, so the bridge carries what a screen shows.
private fun Flow<BackupProgress?>.toMessages() =
    filterNotNull().paced().map { BackupProgressMessage(it.done, it.total) }

/** Null when [text] is given but isn't a recovery key. */
internal class Typed(val passphrase: Passphrase?)

/** Parses what the user typed at the bridge, once: hosts never pass raw text on. */
internal fun typed(text: String?): Typed? =
    when (text) {
        null -> Typed(null)
        else -> Passphrase.parse(text)?.let(::Typed)
    }
