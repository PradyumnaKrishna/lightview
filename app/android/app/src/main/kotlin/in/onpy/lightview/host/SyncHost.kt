// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.host

import `in`.onpy.lightview.engine.backup.sync.Devices
import `in`.onpy.lightview.engine.backup.sync.DriveData
import `in`.onpy.lightview.engine.backup.sync.RemoveDevice
import `in`.onpy.lightview.engine.backup.sync.SyncProblem
import `in`.onpy.lightview.engine.backup.sync.SyncStatus
import `in`.onpy.lightview.engine.backup.sync.TurnOn
import `in`.onpy.lightview.engine.backup.sync.Unlock
import `in`.onpy.lightview.engine.backup.sync.crypto.TurnOnRefusal
import `in`.onpy.lightview.engine.backup.sync.state.IntentKind
import `in`.onpy.lightview.engine.backup.sync.state.IntentState
import `in`.onpy.lightview.engine.library.connections.SignInResult
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.host.sync.DeleteDriveDataCancelledMessage
import `in`.onpy.lightview.host.sync.DeleteDriveDataFailedMessage
import `in`.onpy.lightview.host.sync.DeleteDriveDataMessage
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

internal class SyncHost(private val engine: EngineCalls, private val requests: ActivityRequests) : SyncApi {
    override suspend fun turnOn(passphrase: String?): TurnOnMessage {
        when (val allowed = engine { drive.allowAppData(requests.consentScreen) }) {
            is SignInResult.SignedIn -> {
                Unit
            }

            SignInResult.Cancelled -> {
                return TurnOnCancelledMessage()
            }

            is SignInResult.Failed -> {
                return TurnOnFailedMessage(allowed.error.toMessage())
            }

            is SignInResult.OtherAccount, SignInResult.NoClient, SignInResult.ClientRefused -> {
                return TurnOnFailedMessage(SyncProblemMessage.SIGNED_OUT)
            }
        }
        // Only the form is checked here; whether it opens the library is the engine's, later.
        val given = typed(passphrase) ?: return TurnOnWrongPassphraseMessage()
        return engine { sync.control.turnOn(given.passphrase) }.toMessage()
    }

    override suspend fun turnOnOutcome(): TurnOnMessage = engine { sync.control.turnOnOutcome() }.toMessage()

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

    override suspend fun turnOff() = engine { sync.control.turnOff() }

    override suspend fun driveData(): DriveDataMessage =
        when (engine { sync.control.driveData() }) {
            DriveData.Exists -> DriveDataMessage.EXISTS
            DriveData.None -> DriveDataMessage.NONE
            DriveData.Unknown -> DriveDataMessage.UNKNOWN
        }

    override suspend fun driveSpace(): DriveSpaceMessage? =
        engine { sync.control.driveSpace() }?.let {
            DriveSpaceMessage(it.total, it.choices, it.previews, it.free)
        }

    override suspend fun findDriveData(): DriveDataMessage =
        // No consent screen: a consent that would be needed reads as cancelled.
        when (engine { drive.allowAppData(null) }) {
            is SignInResult.SignedIn -> {
                driveData()
            }

            // Never given on this account: no device of it ever synced.
            SignInResult.Cancelled -> {
                DriveDataMessage.NONE
            }

            is SignInResult.Failed, is SignInResult.OtherAccount, SignInResult.NoClient, SignInResult.ClientRefused -> {
                DriveDataMessage.UNKNOWN
            }
        }

    override suspend fun deleteDriveData(): DeleteDriveDataMessage {
        when (val allowed = engine { drive.allowAppData(requests.consentScreen) }) {
            is SignInResult.SignedIn -> {
                Unit
            }

            SignInResult.Cancelled -> {
                return DeleteDriveDataCancelledMessage()
            }

            is SignInResult.Failed -> {
                return DeleteDriveDataFailedMessage(allowed.error.toMessage())
            }

            is SignInResult.OtherAccount, SignInResult.NoClient, SignInResult.ClientRefused -> {
                return DeleteDriveDataFailedMessage(SyncProblemMessage.SIGNED_OUT)
            }
        }
        engine { sync.control.deleteDriveData() }
        return DeleteDriveDataStartedMessage()
    }

    override suspend fun syncNow(onMobileData: Boolean): SyncStatusMessage =
        engine { syncNow(onMobileData).toMessage(sync.intents.value) }

    override suspend fun cancelIntent(id: Long) {
        engine { sync.cancelIntent(id) }
    }

    override suspend fun cancelSync() = engine { sync.cancel() }

    override suspend fun devices(): DevicesMessage =
        when (val devices = engine { sync.devices.list() }) {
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

    override suspend fun removeDevice(stream: String): RemoveDeviceMessage =
        when (val removed = engine { sync.devices.remove(stream) }) {
            is RemoveDevice.Removed -> DeviceRemovedMessage(removed.newKey != null, removed.newKey?.text)
            RemoveDevice.NotJoined, RemoveDevice.ThisDevice -> RemoveDeviceFailedMessage(SyncProblemMessage.UNKNOWN)
        }
}

internal class SyncStatusHost(scope: CoroutineScope, private val engine: EngineCalls) : SyncStatusStreamHandler() {
    private val streaming = Streaming(scope)

    override fun onListen(p0: Any?, sink: PigeonEventSink<SyncStatusMessage>) =
        // Paced: a run reports each file it reads, faster than a page needs to redraw.
        streaming.start({
            engine { combine(sync.status, sync.intents) { status, intents -> status.toMessage(intents) }.paced() }
        }, sink::success, sink::error)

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
                IntentKind.DeleteAll -> SyncIntentKindMessage.DELETE_ALL
            },
        target = target,
        problem = problem?.toMessage(),
        failed = failed,
        left = left?.toLong(),
    )

private fun SyncProblem.toMessage() =
    when (this) {
        is SyncProblem.Unreachable -> error.toMessage()
        SyncProblem.KeyChanged -> SyncProblemMessage.KEY_CHANGED
        is SyncProblem.Damaged -> SyncProblemMessage.DAMAGED
        SyncProblem.DriveFull -> SyncProblemMessage.NO_SPACE
        is SyncProblem.Rollback -> SyncProblemMessage.ROLLBACK
        is SyncProblem.NeedsUpdate -> SyncProblemMessage.NEEDS_UPDATE
        is SyncProblem.LibraryDeleted -> SyncProblemMessage.LIBRARY_DELETED
    }

// A translation only: core judges the errors, and Pigeon files can't share enums.
private fun SourceError.toMessage() =
    when (this) {
        SourceError.AuthExpired, SourceError.PermissionRevoked -> SyncProblemMessage.SIGNED_OUT
        SourceError.Offline, SourceError.RateLimited -> SyncProblemMessage.OFFLINE
        else -> SyncProblemMessage.UNKNOWN
    }
