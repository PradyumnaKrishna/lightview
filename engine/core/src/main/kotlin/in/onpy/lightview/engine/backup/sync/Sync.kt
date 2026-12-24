// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup.sync

import `in`.onpy.lightview.engine.backup.file.BackupLevel
import `in`.onpy.lightview.engine.backup.keys.BackupKey
import `in`.onpy.lightview.engine.backup.keys.BackupKeys
import `in`.onpy.lightview.engine.backup.keys.NewPassphrase
import `in`.onpy.lightview.engine.backup.keys.Passphrase
import `in`.onpy.lightview.engine.backup.sync.crypto.TurnOnRefusal
import `in`.onpy.lightview.engine.backup.sync.format.ItemKind
import `in`.onpy.lightview.engine.backup.sync.space.DriveSpace
import `in`.onpy.lightview.engine.backup.sync.state.IntentKind
import `in`.onpy.lightview.engine.backup.sync.state.IntentState
import `in`.onpy.lightview.engine.backup.sync.state.Intents
import `in`.onpy.lightview.engine.backup.sync.state.SyncStore
import `in`.onpy.lightview.engine.common.Logger
import `in`.onpy.lightview.engine.common.Preference
import `in`.onpy.lightview.engine.library.details.OtherDevices
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.work.NowAction
import `in`.onpy.lightview.engine.work.Pipeline
import `in`.onpy.lightview.engine.work.StageId
import `in`.onpy.lightview.engine.work.Wait
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Duration
import java.time.Instant

/**
 * On while this device keeps the library's data key (under the Keystore). While this phone can't
 * take the head key epoch, or the library was deleted from Drive, nothing is written: core keeps
 * that stop ([SyncStore.stop]) and its writers check it; the stages only skip work it stops.
 * Failures never stop browsing. Blocks: call off the main thread.
 */
class Sync internal constructor(
    private val shared: SyncShared,
    /** Each user action writes an intent and asks for the stage that publishes it; none talks to Drive. */
    private val asked: Intents,
    backupKeys: BackupKeys,
    syncBackup: Preference<BackupLevel>,
    /** The earliest capture time in the preview scope; [Long.MAX_VALUE] for none. */
    previewsSince: () -> Long,
    scope: CoroutineScope,
    log: Logger = Logger.None,
) {
    private val keysStage = KeysStage(shared, asked, backupKeys)

    private val choices = ChoicesStage(shared, keysStage, log)

    internal val others: OtherDevices = choices

    internal val stages: List<Pipeline.Stage> =
        listOf(
            keysStage,
            choices,
            FetchStage(shared, StageId.FetchDetails, setOf(ItemKind.Details), previewsSince),
            FetchStage(shared, StageId.FetchPreviews, setOf(ItemKind.Preview), previewsSince),
            UploadStage(shared, choices, syncBackup),
            CopyStage(shared, keysStage, syncBackup),
        )

    val control = SyncControl(shared, asked)

    val devices = SyncDevices(shared, asked, backupKeys)

    val status: StateFlow<SyncStatus> = shared.state.status.asStateFlow()

    /**
     * The asks the user made of sync, with a delete's files left. Read again at each step of the lanes,
     * as a stage that publishes an ask records it in no flow.
     */
    val intents: StateFlow<List<IntentState>> =
        shared.work.status
            .map { intentStates() }
            .stateIn(scope, SharingStarted.Eagerly, emptyList())

    private fun intentStates() =
        asked.states().map { if (it.kind == IntentKind.DeleteAll) it.copy(left = shared.state.deleteLeft) else it }

    fun cancelIntent(id: Long): Boolean {
        if (!asked.cancel(id)) return false
        shared.askForUser(StageId.Keys)
        return true
    }

    /** Not within [OPENED_AGAIN] of the last sync, so switching apps doesn't sync each time. */
    internal fun opened() {
        if (shared.joined.membership() == null) return
        val last = shared.state.status.value.lastSynced
        if (last != null && Duration.between(last, shared.clock.instant()) < OPENED_AGAIN) return
        shared.askChoices(Duration.ZERO)
    }

    internal fun syncNow(): SyncStatus {
        if (shared.joined.membership() != null) {
            val now = shared.clock.instant()
            shared.requests.update { it.copy(choicesAt = now).lettingThrough(NowAction.Sync.unpaused, now) }
            shared.work.ask(StageId.Choices)
        }
        return shared.state.status.value
    }

    /** Changes wait [SOON] for more of them; once the user leaves the app, none come. */
    internal fun leaving() {
        if (shared.joined.membership() == null) return
        val now = shared.clock.instant()
        if (shared.requests
                .get()
                .choicesAt
                ?.isAfter(now) != true
        ) {
            return
        }
        shared.requests.update { it.copy(choicesAt = now) }
        shared.work.askWhileOpen(StageId.Choices)
    }

    internal fun requestSoon() {
        if (shared.joined.membership() != null) shared.askChoices(SOON)
    }

    /** Slices started after this aren't affected. */
    fun cancel() = shared.lock.cancel()
}

/** Turning sync on and off, and what it keeps in Drive. Blocks: call off the main thread. */
class SyncControl internal constructor(private val shared: SyncShared, private val intents: Intents) {
    /** Once, as the engine starts. */
    internal suspend fun start() {
        // A deletion of Drive's data asked before the process ended, sync not yet off: off now.
        if (intents.states().any { it.kind == IntentKind.DeleteAll } && shared.joined.membership() != null) {
            shared.lock.holding { switchOff(clearLastSynced = true) }
        }
        shared.state.status.value = shared.state.load()
    }

    /**
     * Called holding the lock ([SyncLock.holding]), so a slice under way (a Keys stage keeping
     * what it joined) ends first and can't turn sync back on.
     */
    private fun switchOff(clearLastSynced: Boolean) {
        shared.lock.cancel()
        shared.joined.forget()
        shared.state.keysProblem = null
        shared.store.stop = null
        shared.state.turningOn.cancel()
        shared.state.turnOnWait.value = null
        shared.requests.update { it.copy(choicesAt = null) }
        intents.clear()
        shared.state.status.update {
            SyncStatus(
                on = false,
                lastSynced = it.lastSynced.takeUnless { clearLastSynced },
                problem = null,
                keyReplaced = it.keyReplaced,
            )
        }
        shared.state.save()
        shared.state.notices.problem(null)
    }

    /**
     * Returns at once, as deriving the passphrase's key takes seconds. A library is started only
     * with a passphrase the user was shown and is kept here.
     */
    fun turnOn(passphrase: Passphrase?): TurnOn {
        intents.turnOn(passphrase)
        shared.state.turnOnWait.value = null
        shared.state.turningOn.request()
        shared.state.showTurningOn()
        shared.askForUser(StageId.Keys)
        return TurnOn.Started
    }

    suspend fun turnOnOutcome(): TurnOn =
        withTimeoutOrNull(OUTCOME_WAIT.toMillis()) {
            combine(
                shared.state.turningOn.state,
                shared.work.status,
                shared.state.turnOnWait,
            ) { asked, pipeline, unreached ->
                when (asked) {
                    null -> {
                        TurnOn.Failed(SourceError.Unknown)
                    }

                    Unlock.State.Asked -> {
                        (pipeline.stages.firstOrNull { it.id == StageId.Keys }?.waiting ?: unreached)
                            ?.let(TurnOn::Waiting)
                    }

                    is Unlock.State.On -> {
                        TurnOn.Done(asked.created)
                    }

                    is Unlock.State.NeedsKey -> {
                        if (asked.wrong) {
                            TurnOn.WrongPassphrase
                        } else {
                            TurnOn.NeedsPassphrase(asked.libraryExists)
                        }
                    }

                    is Unlock.State.Refused -> {
                        TurnOn.Refused(asked.refusal)
                    }

                    is Unlock.State.Failed -> {
                        TurnOn.Failed(asked.error)
                    }
                }
            }.filterNotNull().first()
        } ?: TurnOn.Waiting(null)

    suspend fun turnOff() {
        // A slice under way stops before its next file; a Keys stage ends first.
        shared.lock.cancel()
        shared.lock.holding { switchOff(clearLastSynced = false) }
    }

    /**
     * The way out when the passphrase is lost, so it needs only the folder's grant. Turning sync on
     * meanwhile waits for it, then starts a new library.
     */
    suspend fun deleteDriveData() {
        // A slice under way stops before its next file, rather than this waiting for it.
        shared.lock.cancel()
        shared.lock.holding {
            // The intent first: while one is pending, sync stays off ([start]), so a
            // crash before it is switched off here is safe.
            intents.deleteAll(
                shared.joined
                    .membership()
                    ?.key
                    ?.libraryId,
            )
            switchOff(clearLastSynced = true)
            shared.state.deleteLeft = null
            shared.askForUser(StageId.Keys)
        }
    }

    fun driveData(): DriveData {
        if (shared.joined.membership() != null) return DriveData.Exists
        return try {
            if (shared.engines.appData.isEmpty(except = Deletion.PREFIX)) DriveData.None else DriveData.Exists
        } catch (_: SourceException) {
            DriveData.Unknown
        }
    }

    fun driveSpace(): DriveSpace? =
        try {
            DriveSpace.measure(shared.engines.appData, shared.joined.membership()?.key, shared.store)
        } catch (_: SourceException) {
            null
        }
}

/** The library's devices, and the passphrase changes that reach them. Blocks: call off the main thread. */
class SyncDevices internal constructor(
    private val shared: SyncShared,
    private val intents: Intents,
    private val backupKeys: BackupKeys,
) {
    fun list(): Devices {
        if (shared.joined.membership() == null) return Devices.NeedsKey
        val own = shared.store.stream()
        val now = shared.clock.instant()
        return Devices.Listed(
            shared.store
                .peers()
                .map {
                    SyncDevice(
                        stream = it.stream,
                        name = it.name,
                        lastSeen = it.lastSeen,
                        thisDevice = it.stream == own,
                        stale = it.stream != own && Duration.between(it.lastSeen, now) >= STALE,
                    )
                }.sortedByDescending { it.lastSeen },
        )
    }

    /**
     * The new recovery key is drawn while the user's screen lock is fresh (the app asks first);
     * this phone and the other members take it once its epoch is the head.
     */
    fun remove(stream: String): RemoveDevice {
        shared.joined.membership() ?: return RemoveDevice.NotJoined
        if (stream == shared.store.stream()) return RemoveDevice.ThisDevice
        // The removed device holds the recovery key too: a new one, drawn here, goes with the new key.
        val drawn = Passphrase.random().let { NewPassphrase(BackupKey.derive(it), it) }
        // Shown now, kept in the intent; this phone takes it as its own only once the Keys
        // stage publishes it, so a removal cancelled after failing changes nothing.
        val key =
            intents.remove(
                stream,
                drawn,
                shared.engines.choices.log
                    .clockNow(),
            )
        shared.askForUser(StageId.Keys)
        return RemoveDevice.Removed(key.passphrase)
    }

    internal fun keyChanged(new: NewPassphrase) {
        shared.state.status.update { it.copy(keyReplaced = false) }
        if (shared.joined.membership() == null) return
        intents.changeKey(
            new,
            shared.engines.choices.log
                .clockNow(),
        )
        shared.askForUser(StageId.Keys)
    }

    internal fun keyShown() {
        if (!shared.state.status.value.keyReplaced) return
        backupKeys.markReplaced(false)
        shared.state.status.update { it.copy(keyReplaced = false) }
    }
}

/** Opening the app again within this brings nothing new often enough to sync. */
private val OPENED_AGAIN: Duration = Duration.ofMinutes(5)

/** The user's own changes go out within this. */
private val SOON: Duration = Duration.ofSeconds(30)

private val OUTCOME_WAIT: Duration = Duration.ofMinutes(1)

private val STALE: Duration = Duration.ofDays(90)

data class SyncStatus(
    val on: Boolean,
    val lastSynced: Instant?,
    val problem: SyncProblem?,
    val turningOn: Unlock.State? = null,
    val keyReplaced: Boolean = false,
)

sealed interface Devices {
    data class Listed(val devices: List<SyncDevice>) : Devices

    data object NeedsKey : Devices
}

sealed interface RemoveDevice {
    /** [newKey] is null when the library doesn't sign yet and removing only tidies. */
    data class Removed(val newKey: Passphrase?) : RemoveDevice

    data object NotJoined : RemoveDevice

    data object ThisDevice : RemoveDevice
}

sealed interface TurnOn {
    data object Started : TurnOn

    /** [why] is null while still under way. */
    data class Waiting(val why: Wait?) : TurnOn

    data class Done(val created: Boolean) : TurnOn

    data class NeedsPassphrase(val libraryExists: Boolean) : TurnOn

    data object WrongPassphrase : TurnOn

    data class Refused(val refusal: TurnOnRefusal) : TurnOn

    data class Failed(val error: SourceError) : TurnOn
}

enum class DriveData { Exists, None, Unknown }

data class SyncDevice(
    val stream: String,
    val name: String,
    val lastSeen: Instant,
    val thisDevice: Boolean,
    val stale: Boolean,
)
