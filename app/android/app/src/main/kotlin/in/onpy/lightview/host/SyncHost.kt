// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.host

import `in`.onpy.lightview.engine.android.CopyAction
import `in`.onpy.lightview.engine.android.DeleteDriveData
import `in`.onpy.lightview.engine.android.Devices
import `in`.onpy.lightview.engine.android.DriveData
import `in`.onpy.lightview.engine.android.LightViewEngine
import `in`.onpy.lightview.engine.android.RemoveDevice
import `in`.onpy.lightview.engine.android.SignInResult
import `in`.onpy.lightview.engine.android.SyncStatus
import `in`.onpy.lightview.engine.android.TurnOn
import `in`.onpy.lightview.engine.backup.BackupLevel
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.sync.IntentKind
import `in`.onpy.lightview.engine.sync.IntentState
import `in`.onpy.lightview.engine.sync.SyncProblem
import `in`.onpy.lightview.engine.sync.TurnOnRefusal
import `in`.onpy.lightview.engine.sync.Unlock
import `in`.onpy.lightview.host.sync.CopyLevelMessage
import `in`.onpy.lightview.host.sync.DeleteDriveDataCancelledMessage
import `in`.onpy.lightview.host.sync.DeleteDriveDataFailedMessage
import `in`.onpy.lightview.host.sync.DeleteDriveDataMessage
import `in`.onpy.lightview.host.sync.DeleteDriveDataRefusedMessage
import `in`.onpy.lightview.host.sync.DeleteDriveDataStartedMessage
import `in`.onpy.lightview.host.sync.DeviceRemovedMessage
import `in`.onpy.lightview.host.sync.DevicesListedMessage
import `in`.onpy.lightview.host.sync.DevicesMessage
import `in`.onpy.lightview.host.sync.DevicesNeedKeyMessage
import `in`.onpy.lightview.host.sync.DriveDataMessage
import `in`.onpy.lightview.host.sync.DriveSpaceMessage
import `in`.onpy.lightview.host.sync.PigeonEventSink
import `in`.onpy.lightview.host.sync.RemoveDeviceFailedMessage
import `in`.onpy.lightview.host.sync.RemoveDeviceMessage
import `in`.onpy.lightview.host.sync.SyncApi
import `in`.onpy.lightview.host.sync.SyncCopyMessage
import `in`.onpy.lightview.host.sync.SyncDeviceMessage
import `in`.onpy.lightview.host.sync.SyncIntentKindMessage
import `in`.onpy.lightview.host.sync.SyncIntentMessage
import `in`.onpy.lightview.host.sync.SyncProblemMessage
import `in`.onpy.lightview.host.sync.SyncStatusMessage
import `in`.onpy.lightview.host.sync.SyncStatusStreamHandler
import `in`.onpy.lightview.host.sync.TurnOnCancelledMessage
import `in`.onpy.lightview.host.sync.TurnOnFailedMessage
import `in`.onpy.lightview.host.sync.TurnOnMessage
import `in`.onpy.lightview.host.sync.TurnOnNeedsPassphraseMessage
import `in`.onpy.lightview.host.sync.TurnOnRefusalMessage
import `in`.onpy.lightview.host.sync.TurnOnRefusedMessage
import `in`.onpy.lightview.host.sync.TurnOnStartedMessage
import `in`.onpy.lightview.host.sync.TurnOnWaitingMessage
import `in`.onpy.lightview.host.sync.TurnOnWrongPassphraseMessage
import `in`.onpy.lightview.host.sync.TurnedOnMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Drive sync of choices over contract v2. */
internal class SyncHost(private val engine: () -> LightViewEngine, private val requests: ActivityRequests) : SyncApi {
    override suspend fun turnOn(passphrase: String?): TurnOnMessage {
        when (val allowed = engine().drive.allowAppData(requests::consent)) {
            is SignInResult.SignedIn -> Unit
            SignInResult.Cancelled -> return TurnOnCancelledMessage()
            is SignInResult.Failed -> return TurnOnFailedMessage(allowed.error.toMessage())
            is SignInResult.OtherAccount -> return TurnOnFailedMessage(SyncProblemMessage.SIGNED_OUT)
        }
        // Only the form is checked here; whether it opens the library is the engine's, later.
        val given = typed(passphrase) ?: return TurnOnWrongPassphraseMessage()
        return io { engine().sync.turnOn(given.passphrase) }.toMessage()
    }

    override suspend fun turnOnOutcome(): TurnOnMessage = io { engine().sync.turnOnOutcome() }.toMessage()

    private fun TurnOn.toMessage() =
        when (this) {
            TurnOn.Started -> {
                TurnOnStartedMessage()
            }

            is TurnOn.Waiting -> {
                TurnOnWaitingMessage()
            }

            is TurnOn.Done -> {
                TurnedOnMessage(created)
            }

            is TurnOn.NeedsPassphrase -> {
                TurnOnNeedsPassphraseMessage(libraryExists)
            }

            TurnOn.WrongPassphrase -> {
                TurnOnWrongPassphraseMessage()
            }

            is TurnOn.Refused -> {
                TurnOnRefusedMessage(
                    when (refusal) {
                        TurnOnRefusal.NewerApp -> TurnOnRefusalMessage.NEWER_APP
                        TurnOnRefusal.Damaged -> TurnOnRefusalMessage.DAMAGED
                    },
                )
            }

            is TurnOn.Failed -> {
                TurnOnFailedMessage(error.toMessage())
            }
        }

    override suspend fun turnOff() = io { engine().sync.turnOff() }

    override suspend fun driveData(): DriveDataMessage =
        when (io { engine().sync.driveData() }) {
            DriveData.Exists -> DriveDataMessage.EXISTS
            DriveData.None -> DriveDataMessage.NONE
            DriveData.Unknown -> DriveDataMessage.UNKNOWN
        }

    override suspend fun driveSpace(): DriveSpaceMessage? =
        io { engine().driveSpace() }?.let {
            DriveSpaceMessage(it.total, it.choices, it.details, it.previews, it.copies, it.free)
        }

    override suspend fun findDriveData(): DriveDataMessage =
        // No consent screen: a consent that would be needed reads as cancelled.
        when (engine().drive.allowAppData { null }) {
            is SignInResult.SignedIn -> driveData()

            // Never given on this account: no device of it ever synced.
            SignInResult.Cancelled -> DriveDataMessage.NONE

            is SignInResult.Failed, is SignInResult.OtherAccount -> DriveDataMessage.UNKNOWN
        }

    override suspend fun deleteDriveData(): DeleteDriveDataMessage {
        when (val allowed = engine().drive.allowAppData(requests::consent)) {
            is SignInResult.SignedIn -> Unit
            SignInResult.Cancelled -> return DeleteDriveDataCancelledMessage()
            is SignInResult.Failed -> return DeleteDriveDataFailedMessage(allowed.error.toMessage())
            is SignInResult.OtherAccount -> return DeleteDriveDataFailedMessage(SyncProblemMessage.SIGNED_OUT)
        }
        return when (val asked = io { engine().sync.deleteDriveData() }) {
            DeleteDriveData.Started -> DeleteDriveDataStartedMessage()
            is DeleteDriveData.NeedsUpdate -> DeleteDriveDataRefusedMessage(asked.device)
        }
    }

    override suspend fun syncNow(): SyncStatusMessage =
        io { engine().sync.syncNow() }.toMessage(
            engine()
                .pipeline.status.value.intents,
        )

    override suspend fun cancelIntent(id: Long) {
        io { engine().sync.cancelIntent(id) }
    }

    override suspend fun cancelSync() = io { engine().sync.cancel() }

    override suspend fun backUpNow() = io { engine().sync.backUpNow() }

    override suspend fun devices(): DevicesMessage =
        when (val devices = io { engine().sync.devices() }) {
            is Devices.Listed -> {
                DevicesListedMessage(
                    devices.devices.map {
                        SyncDeviceMessage(
                            it.stream,
                            it.name,
                            it.lastSeen.toEpochMilli(),
                            it.thisDevice,
                            it.stale,
                        )
                    },
                )
            }

            Devices.NeedsKey -> {
                DevicesNeedKeyMessage()
            }
        }

    override suspend fun copies(): List<SyncCopyMessage> =
        io { engine().sync.copies() }.map {
            SyncCopyMessage(
                it.id,
                it.at.toEpochMilli(),
                it.device,
                when (it.level) {
                    BackupLevel.Data -> CopyLevelMessage.DATA
                    BackupLevel.Details -> CopyLevelMessage.DETAILS
                    BackupLevel.Complete -> CopyLevelMessage.COMPLETE
                },
                it.bytes,
                it.thisDevice,
            )
        }

    override suspend fun restoreCopy(id: String): SyncProblemMessage? = io { engine().sync.restoreCopy(id) }.toMessage()

    override suspend fun revertChoices(id: String): SyncProblemMessage? =
        io { engine().sync.revertChoices(id) }.toMessage()

    private fun CopyAction.toMessage() =
        when (this) {
            CopyAction.Done -> null
            CopyAction.NotJoined -> SyncProblemMessage.UNKNOWN
            CopyAction.NoSuchCopy -> SyncProblemMessage.DAMAGED
            is CopyAction.Failed -> problem.toMessage()
        }

    override suspend fun removeDevice(stream: String): RemoveDeviceMessage =
        when (val removed = io { engine().sync.removeDevice(stream) }) {
            is RemoveDevice.Removed -> DeviceRemovedMessage(removed.newKey != null, removed.newKey?.text)
            RemoveDevice.NotJoined, RemoveDevice.ThisDevice -> RemoveDeviceFailedMessage(SyncProblemMessage.UNKNOWN)
        }
}

/** The sync status, pushed as it changes (progress as a run reads files), over contract v2. */
internal class SyncStatusHost(scope: CoroutineScope, private val engine: () -> LightViewEngine) :
    SyncStatusStreamHandler() {
    private val streaming = Streaming(scope)

    override fun onListen(p0: Any?, sink: PigeonEventSink<SyncStatusMessage>) =
        // Paced: a run reports each file it reads, faster than a page needs to redraw. The
        // user's asks come from the pipeline's status, which updates at each of its steps.
        streaming.start({
            val engine = engine()
            combine(
                engine.sync.status,
                engine.pipeline.status
                    .map { it.intents }
                    .distinctUntilChanged(),
            ) { status, intents -> status.toMessage(intents) }.paced()
        }, sink::success) {
            sink.error("engine", it.message, null)
        }

    override fun onCancel(p0: Any?) = streaming.stop()
}

private fun SyncStatus.toMessage(intents: List<IntentState>) =
    SyncStatusMessage(
        on = on,
        lastSynced = lastSynced?.toEpochMilli(),
        problem = problem?.toMessage(),
        problemDevice =
            when (val p = problem) {
                is SyncProblem.Rollback -> p.device
                is SyncProblem.NeedsUpdate -> p.device
                is SyncProblem.LibraryDeleted -> p.device
                else -> null
            },
        problemAt = (problem as? SyncProblem.LibraryDeleted)?.at?.toEpochMilli(),
        unlocking = turningOn == Unlock.State.Asked,
        needsKey = turningOn is Unlock.State.NeedsKey,
        intents = intents.map { it.toMessage() },
        keyReplaced = keyReplaced,
    )

private fun IntentState.toMessage() =
    SyncIntentMessage(
        id = id,
        kind =
            when (kind) {
                IntentKind.TurnOn -> SyncIntentKindMessage.TURN_ON
                IntentKind.Remove -> SyncIntentKindMessage.REMOVE
                IntentKind.ChangeKey -> SyncIntentKindMessage.CHANGE_KEY
                IntentKind.Restore -> SyncIntentKindMessage.RESTORE
                IntentKind.Revert -> SyncIntentKindMessage.REVERT
                IntentKind.DeleteAll -> SyncIntentKindMessage.DELETE_ALL
            },
        target = target,
        problem = problem?.toMessage(),
        failed = failed,
    )

private fun SyncProblem.toMessage() =
    when (this) {
        is SyncProblem.Unreachable -> error.toMessage()
        SyncProblem.KeyChanged -> SyncProblemMessage.KEY_CHANGED
        SyncProblem.PassphraseChanged -> SyncProblemMessage.PASSPHRASE_CHANGED
        is SyncProblem.Damaged -> SyncProblemMessage.DAMAGED
        SyncProblem.DriveFull -> SyncProblemMessage.NO_SPACE
        is SyncProblem.Rollback -> SyncProblemMessage.ROLLBACK
        is SyncProblem.NeedsUpdate -> SyncProblemMessage.NEEDS_UPDATE
        is SyncProblem.LibraryDeleted -> SyncProblemMessage.LIBRARY_DELETED
        SyncProblem.LibraryGone -> SyncProblemMessage.LIBRARY_GONE
    }

// A translation only: core judges the errors, and Pigeon files can't share enums.
private fun SourceError.toMessage() =
    when (this) {
        SourceError.AuthExpired, SourceError.PermissionRevoked -> SyncProblemMessage.SIGNED_OUT
        SourceError.Offline, SourceError.RateLimited -> SyncProblemMessage.OFFLINE
        else -> SyncProblemMessage.UNKNOWN
    }
