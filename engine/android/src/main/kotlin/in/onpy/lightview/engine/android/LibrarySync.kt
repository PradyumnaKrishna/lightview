// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.content.Context
import android.os.Build
import androidx.work.WorkManager
import `in`.onpy.lightview.engine.android.work.SyncWork
import `in`.onpy.lightview.engine.backup.Passphrase
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.sync.AppData
import `in`.onpy.lightview.engine.sync.AppDataFile
import `in`.onpy.lightview.engine.sync.ChoiceSync
import `in`.onpy.lightview.engine.sync.DataKey
import `in`.onpy.lightview.engine.sync.Joined
import `in`.onpy.lightview.engine.sync.Keyring
import `in`.onpy.lightview.engine.sync.KeyringStanding
import `in`.onpy.lightview.engine.sync.joinLibrary
import `in`.onpy.lightview.engine.sync.readKeyring
import `in`.onpy.lightview.engine.sync.standing
import `in`.onpy.lightview.engine.user.UserData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Base64

/**
 * Keeps the user's choices the same on every device of the library, through Light View's
 * hidden folder in Drive ([ChoiceSync]). It is on while this
 * device keeps the library's data key (under the Keystore): [turnOn] joins or starts the
 * library's data, [turnOff] forgets the key and leaves the data on Drive.
 *
 * **One salt per library.** After joining or starting, this phone's passphrase key is the
 * one the keyring is wrapped with (same salt), so each sync checks cheaply, with no
 * scrypt, how the keyring stands to it ([checkKeyring]):
 * - wrapped with this phone's key: in step;
 * - unchanged since this phone last saw it, but this phone's passphrase changed since:
 *   the change was made here, so the keyring is wrapped again with the new key;
 * - otherwise another device changed the passphrase: [SyncProblem.PassphraseChanged] on
 *   every run until the user enters the new one ([turnOn] with it). Never overwritten.
 *
 * Runs in background work ([SyncWork]): soon after each change of choices, and every few
 * hours to pick up other devices' changes. Failures never stop browsing; they show in
 * [status] and, when only the user can fix them, as a notification.
 *
 * @param appData Drive's app data, over the `drive.appdata` token only.
 */
class LibrarySync internal constructor(
    context: Context,
    private val appData: AppData,
    private val user: UserData,
    private val keys: BackupKeys,
    private val store: SecretStore,
    private val workManager: WorkManager,
    private val clock: Clock,
    /** Where the first sync after turning on runs, so turning on returns at once. */
    private val scope: CoroutineScope,
    /** The library's settings now: sync follows Pause and Mobile data as reading does. */
    private val settings: () -> EngineSettings,
    /** Where each sync is logged beside index and preview runs (Settings › Background › Recent runs). */
    private val reliability: Reliability,
) {
    private val notifications = SyncNotifications(context)
    private val running = Mutex()

    /** Set by [cancel]; the run under way stops before its next file. */
    @Volatile private var cancelled = false
    private val state = MutableStateFlow(load())

    val status: StateFlow<SyncStatus> = state.asStateFlow()

    /**
     * What this phone keeps while on, as one Keystore entry: the library's data key, the
     * keyring's Drive file, and the salt the keyring had when this phone last joined or
     * wrapped it.
     */
    private class Joining(val key: DataKey, val keyringFile: String, val salt: ByteArray) {
        fun encode(): String =
            JSONObject()
                .put("dataKey", key.encode())
                .put("keyring", keyringFile)
                .put("salt", Base64.getEncoder().encodeToString(salt))
                .toString()

        companion object {
            fun decode(text: String): Joining =
                JSONObject(text).let {
                    Joining(
                        DataKey.decode(it.getString("dataKey")),
                        it.getString("keyring"),
                        Base64.getDecoder().decode(it.getString("salt")),
                    )
                }
        }
    }

    /** Decrypted once: read on every change of choices ([requestSoon]) and every sync. */
    @Volatile private var joined: Joining? = null

    private fun joining(): Joining? =
        joined ?: try {
            store.load()?.let(Joining::decode)?.also { joined = it }
        } catch (_: JSONException) {
            // Kept by an early build (the data key alone): joined again on the next turn-on.
            null
        }

    private fun keepJoining(joining: Joining) {
        store.save(joining.encode())
        joined = joining
    }

    /** Off here: the key forgotten, work cancelled, nothing shown; [lastSynced] kept unless cleared. */
    private fun switchOff(clearLastSynced: Boolean) {
        store.delete()
        joined = null
        SyncWork.cancel(workManager)
        state.value =
            SyncStatus(
                on = false,
                lastSynced = state.value.lastSynced.takeUnless { clearLastSynced },
                problem = null,
                progress = null,
            )
        save()
        notifications.progress(null)
        notifications.problem(null)
    }

    /**
     * Joins this device to the library's data on Drive, or starts it, then starts the first
     * sync in the background ([status] shows its progress) and returns. Needs the user's
     * leave for the hidden folder first ([DriveAccess.allowAppData]).
     *
     * A library is started only with a passphrase the user was shown and is kept here
     * ([BackupKeys.passphrase]); otherwise [TurnOn.NeedsPassphrase] with `libraryExists`
     * false asks the app to make one first. Joining uses this phone's key when the keyring
     * was wrapped with it, else [passphrase] or the one kept here. The passphrase that
     * opens the library becomes this phone's, kept with the library's salt, so it is the
     * one shown and used for backups from now on.
     */
    suspend fun turnOn(passphrase: Passphrase?): TurnOn =
        withContext(Dispatchers.IO) {
            running.withLock {
                val kept = keys.kept()
                // Read after the app's credential prompt; locked or unknown, the user is asked instead.
                val keptPassphrase = (keys.passphrase() as? PassphraseRead.Known)?.passphrase
                val tried = passphrase ?: keptPassphrase
                val joined =
                    try {
                        joinLibrary(appData, kept, tried, startWith = kept?.takeIf { keys.passphraseKnown() })
                    } catch (e: SourceException) {
                        return@withLock TurnOn.Failed(e.error)
                    }
                when (joined) {
                    is Joined.Ready -> {
                        keepJoining(Joining(joined.key, joined.keyring.id, joined.passphraseKey.salt))
                        // Opened with a passphrase, not with the key kept here: it becomes this phone's.
                        if (tried != null && (kept == null || !joined.passphraseKey.sameAs(kept))) {
                            keys.adopt(tried, joined.passphraseKey)
                        }
                        SyncWork.schedule(workManager, settings())
                        state.value = state.value.copy(on = true, problem = null)
                        save()
                        scope.launch { syncNow() }
                        TurnOn.Done(created = joined.created)
                    }

                    is Joined.NeedsPassphrase -> {
                        TurnOn.NeedsPassphrase(joined.libraryExists)
                    }

                    // This phone's own passphrase is another one: ask, rather than say the user typed it wrong.
                    Joined.WrongPassphrase -> {
                        if (passphrase == null) TurnOn.NeedsPassphrase(libraryExists = true) else TurnOn.WrongPassphrase
                    }

                    is Joined.Invalid -> {
                        TurnOn.Refused(joined.reason)
                    }
                }
            }
        }

    /** After this phone's passphrase changed: a sync now wraps the keyring with it ([checkKeyring]). */
    fun passphraseChanged() {
        if (joining() != null) scope.launch { syncNow() }
    }

    /** Stops syncing here: forgets the key; the data on Drive and this device's choices stay. */
    fun turnOff() = switchOff(clearLastSynced = false)

    /**
     * Deletes everything Light View keeps in Drive's hidden folder (the keyring, every
     * device's batches and snapshots, the device entries) and turns sync off here: the way
     * out when the passphrase is lost. Needs only the folder's grant, not the passphrase.
     * The choices on this phone stay; turning sync on again starts the library afresh with
     * a new passphrase, and other devices join it as new.
     *
     * Deleting can stop part-way (offline): what is left is deleted by calling again, and
     * a keyring left behind keeps sync off until then.
     */
    suspend fun deleteDriveData(): DeleteDriveData =
        withContext(Dispatchers.IO) {
            running.withLock {
                try {
                    // The keyring last: if deleting stops part-way, nobody joins a half-emptied library.
                    val files = appData.list().sortedBy { it.name == Keyring.FILE }
                    files.forEach { file ->
                        try {
                            appData.delete(file.id)
                        } catch (e: SourceException) {
                            if (e.error != SourceError.NotFound) throw e
                        }
                    }
                    user.startSyncStream("")
                    switchOff(clearLastSynced = true)
                    DeleteDriveData.Deleted(files.size)
                } catch (e: SourceException) {
                    DeleteDriveData.Failed(e.error)
                }
            }
        }

    /**
     * A background sync ([SyncWork]): none while the library is paused, so Pause holds every
     * transfer; null then. Sync now, which the user taps, always runs ([syncNow]).
     */
    suspend fun syncInBackground(): SyncStatus? =
        if (settings().downloadsPaused) null else syncNow(trigger = "background")

    /**
     * The app was opened: brings in other devices' changes, unless a sync finished within
     * [OPENED_AGAIN] (switching apps doesn't sync each time). It follows the library's
     * settings as a background sync does: none while paused, or on mobile data ([metered])
     * when Mobile data is Never.
     */
    suspend fun opened(metered: Boolean) {
        if (joining() == null) return
        val settings = settings()
        if (settings.downloadsPaused || (metered && settings.mobileData == MobileData.Never)) return
        val last = state.value.lastSynced
        if (last != null && Duration.between(last, clock.instant()) < OPENED_AGAIN) return
        syncNow(trigger = "open")
    }

    suspend fun driveData(): DriveData =
        withContext(Dispatchers.IO) {
            if (joining() != null) return@withContext DriveData.Exists
            try {
                if (appData.list().isEmpty()) DriveData.None else DriveData.Exists
            } catch (_: SourceException) {
                DriveData.Unknown
            }
        }

    /**
     * Syncs now when on; at most one run at a time, a second caller waits for the first. Each
     * run is logged ([reliability]) with [trigger]: "now" when the user asked, "open" when
     * the app opened ([opened]), "background".
     */
    suspend fun syncNow(trigger: String = "now"): SyncStatus =
        withContext(Dispatchers.IO) {
            running.withLock {
                val joining = joining() ?: return@withLock state.value.copy(on = false)
                val run = reliability.begin(Reliability.Work.Sync, trigger, foreground = false)
                cancelled = false
                var report: ChoiceSync.Report? = null
                state.value =
                    try {
                        val keyring = checkKeyring(joining)
                        report =
                            ChoiceSync(appData, joining.key, user, Build.MODEL.orEmpty(), clock).run(
                                progress = { done, total ->
                                    SyncProgress(done, total).let {
                                        state.value = state.value.copy(progress = it)
                                        notifications.progress(it)
                                    }
                                },
                                stopped = { cancelled },
                            )
                        // Cancelled: it didn't finish, so when it last did stays as it was.
                        if (report.stopped) {
                            state.value.copy(progress = null)
                        } else {
                            SyncStatus(
                                on = true,
                                lastSynced = clock.instant(),
                                problem = keyring ?: report.problem(),
                                progress = null,
                            )
                        }
                    } catch (e: SourceException) {
                        state.value.copy(on = true, problem = SyncProblem.Unreachable(e.error), progress = null)
                    }
                save()
                notifications.progress(null)
                notifications.problem(state.value.problem)
                logRun(run, state.value.problem, report)
                state.value
            }
        }

    /** Stops the sync under way, if any, before its next file; what it merged stays. */
    fun cancel() {
        cancelled = true
    }

    /** One line for Recent runs: what came in and went out, or what stopped it. */
    private fun logRun(run: Reliability.Run, problem: SyncProblem?, report: ChoiceSync.Report?) {
        val counts = report?.let { "${it.merged} in, ${it.published} out" }
        if (report?.stopped == true) return run.finish(Reliability.Outcome.Stopped, counts)
        when (problem) {
            null -> {
                run.finish(Reliability.Outcome.Done, counts)
            }

            is SyncProblem.Unreachable -> {
                val passes = problem.error == SourceError.Offline || problem.error == SourceError.RateLimited
                run.finish(if (passes) Reliability.Outcome.Waiting else Reliability.Outcome.Failed, problem.error.name)
            }

            else -> {
                run.finish(
                    Reliability.Outcome.Failed,
                    listOfNotNull(problem::class.simpleName, counts).joinToString(" · "),
                )
            }
        }
    }

    /**
     * How the keyring stands to this phone's passphrase key (see the class): null when in
     * step, after wrapping it again when this phone's passphrase changed since it last saw
     * it; [SyncProblem.PassphraseChanged] when another device changed it. Runs under
     * [running], so two wraps never cross.
     *
     * @throws SourceException when Drive can't be reached.
     */
    private fun checkKeyring(joining: Joining): SyncProblem? {
        val file = keyringFile(joining)
        val keyring = (readKeyring(appData, file) as? Keyring.Decoded.Valid)?.keyring ?: return SyncProblem.Damaged(1)
        val kept = keys.kept() ?: return SyncProblem.PassphraseChanged
        return when (standing(keyring, kept, joining.salt)) {
            KeyringStanding.InStep -> {
                null
            }

            KeyringStanding.ChangedHere -> {
                appData.update(file.id, Keyring.wrap(joining.key, kept).encode().toByteArray())
                keepJoining(Joining(joining.key, file.id, kept.salt))
                null
            }

            KeyringStanding.ChangedElsewhere -> {
                SyncProblem.PassphraseChanged
            }
        }
    }

    /** The keyring's file: the one joined, or found again when it was replaced. */
    private fun keyringFile(joining: Joining): AppDataFile =
        appData.file(joining.keyringFile)
            ?: appData.list().firstOrNull { it.name == Keyring.FILE }
            ?: throw SourceException(SourceError.NotFound, "The library's keyring is gone from Drive")

    fun requestSoon() {
        if (joining() != null) SyncWork.soon(workManager, settings())
    }

    /**
     * Every device of the library that keeps its choices in step, as each last said. Only
     * readable once this phone has the user's leave for the hidden folder.
     */
    suspend fun devices(): Devices =
        withContext(Dispatchers.IO) {
            val own = user.syncState().stream
            try {
                Devices.Listed(
                    appData
                        .list()
                        .filter { it.name.startsWith(ChoiceSync.DEVICE_PREFIX) }
                        .mapNotNull { file -> deviceOf(file, own) }
                        .sortedByDescending { it.lastSeen },
                )
            } catch (e: SourceException) {
                if (e.error == SourceError.AuthExpired) Devices.NoAccess else Devices.Unreachable(e.error)
            }
        }

    /** The device a listed entry names: from its properties, read in the listing, or from an older entry's content. */
    private fun deviceOf(file: AppDataFile, own: String): SyncDevice? =
        (ChoiceSync.DeviceEntry.of(file.properties) ?: ChoiceSync.DeviceEntry.fromContent(appData.read(file.id)))
            ?.let { SyncDevice(it.name, it.lastSeen, thisDevice = it.stream == own) }

    private fun ChoiceSync.Report.problem(): SyncProblem? =
        when {
            otherKey > 0 -> SyncProblem.KeyChanged
            damaged > 0 -> SyncProblem.Damaged(damaged)
            else -> null
        }

    private fun load() =
        SyncStatus(
            on = store.load() != null,
            lastSynced = user.lastSynced,
            problem = null,
            progress = null,
        )

    private fun save() {
        user.lastSynced = state.value.lastSynced
    }

    private companion object {
        /** Opening the app again within this brings nothing new often enough to sync. */
        val OPENED_AGAIN: Duration = Duration.ofMinutes(5)
    }
}

/**
 * Whether sync is [on], when it last finished ([lastSynced]), what went wrong in the last
 * run, and how far the run under way is ([progress], null when none runs).
 */
data class SyncStatus(val on: Boolean, val lastSynced: Instant?, val problem: SyncProblem?, val progress: SyncProgress?)

/** Files read from other devices: [done] of [total]. */
data class SyncProgress(val done: Int, val total: Int)

sealed interface Devices {
    data class Listed(val devices: List<SyncDevice>) : Devices

    /** This phone has no leave for the hidden folder yet: it comes with turning sync on. */
    data object NoAccess : Devices

    data class Unreachable(val error: SourceError) : Devices
}

/** Why the last sync did not finish cleanly. */
sealed interface SyncProblem {
    /** Drive could not be reached or refused: [error] says why (signed out, offline, no space). */
    data class Unreachable(val error: SourceError) : SyncProblem

    /** Another device replaced the library's key (a device was removed): enter the passphrase again. */
    data object KeyChanged : SyncProblem

    /** The passphrase was changed on another device: this phone still shows and backs up with the old one. */
    data object PassphraseChanged : SyncProblem

    /** [files] files on Drive were damaged or altered, and were left out. */
    data class Damaged(val files: Int) : SyncProblem
}

sealed interface TurnOn {
    /** On; [created] when this device started the library's data on Drive. */
    data class Done(val created: Boolean) : TurnOn

    data class NeedsPassphrase(val libraryExists: Boolean) : TurnOn

    data object WrongPassphrase : TurnOn

    /** The data on Drive was made by a newer app, or is damaged: [reason] says. */
    data class Refused(val reason: String) : TurnOn

    data class Failed(val error: SourceError) : TurnOn
}

enum class DriveData { Exists, None, Unknown }

/** What [LibrarySync.deleteDriveData] did. */
sealed interface DeleteDriveData {
    /** [files] files deleted; nothing of Light View's is left in Drive. */
    data class Deleted(val files: Int) : DeleteDriveData

    /** Drive couldn't be reached part-way; calling again deletes what is left. */
    data class Failed(val error: SourceError) : DeleteDriveData
}

/** A device of the library: its model, when it last synced, and whether it is this one. */
data class SyncDevice(val name: String, val lastSeen: Instant, val thisDevice: Boolean)
