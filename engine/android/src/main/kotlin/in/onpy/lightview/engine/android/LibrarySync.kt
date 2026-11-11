// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.content.Context
import android.os.Build
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.WorkManager
import `in`.onpy.lightview.engine.android.work.CopyWork
import `in`.onpy.lightview.engine.android.work.SyncWork
import `in`.onpy.lightview.engine.backup.BackupLevel
import `in`.onpy.lightview.engine.backup.LibraryBackup
import `in`.onpy.lightview.engine.backup.Passphrase
import `in`.onpy.lightview.engine.budget.DownloadBudget
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.sync.AppData
import `in`.onpy.lightview.engine.sync.AppDataFile
import `in`.onpy.lightview.engine.sync.ChoiceSync
import `in`.onpy.lightview.engine.sync.ContentSync
import `in`.onpy.lightview.engine.sync.DataKey
import `in`.onpy.lightview.engine.sync.DriveFull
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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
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
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.cancellation.CancellationException

/**
 * Keeps the user's choices the same on every device of the library, through Light View's
 * hidden folder in Drive ([ChoiceSync]), and copies of what each
 * device keeps there ([ContentSync]): every device takes the others' copies, and sends its
 * own as its Also back up setting says ([EngineSettings.syncBackup]). It is on while this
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
 * Choices sync ([syncNow]) is light and runs inline: when the app opens, soon after each
 * change of choices and every few hours in background work ([SyncWork]), and on Sync now.
 * Each of those then queues copies ([copy]) in background work of their own
 * ([CopyWork]), when this device sends any or other devices' packs wait. Failures never
 * stop browsing; they show in [status] and, when only the user can fix them, as a
 * notification.
 *
 * Copies are bulk transfers, so they follow the rules for background downloads, even
 * after Sync now: none while paused or, unless Mobile data allows everything, on mobile
 * data, nor off the charger while Backups only while charging is on ([transfersAllowed],
 * asked before each pack), and both ways within the daily data limit. A run stops before a pass's time is up and queues the next for what is left.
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
    /** Writes and merges packs of kept data. */
    private val backup: LibraryBackup,
    /** The daily limit, which packs share with reads of originals. */
    private val budget: () -> DownloadBudget,
    /** Whether copies may run now: not paused, on a network the user allows, and charging if the user asks. */
    private val transfersAllowed: () -> Boolean,
) {
    private val notifications = SyncNotifications(context)

    /** One choices sync, turn-on or delete at a time. */
    private val running = Mutex()

    /** One run of copies at a time; beside a choices sync, which [copy] never waits for. */
    private val copying = Mutex()

    /** Each run's number, taken as it starts, choices and copies alike. */
    private val runs = AtomicLong()

    /** Runs numbered up to this were cancelled ([cancel]): they stop before their next file; later ones run. */
    @Volatile private var cancelledUpTo = 0L
    private val state = MutableStateFlow(load())

    init {
        // Left by early builds, which kept sync's state there before user.db did.
        context.deleteSharedPreferences("library_sync")
    }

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

    /** Off here: the key forgotten, runs and work cancelled, nothing shown; [lastSynced] kept unless cleared. */
    private fun switchOff(clearLastSynced: Boolean) {
        cancel()
        store.delete()
        joined = null
        SyncWork.cancel(workManager)
        CopyWork.cancel(workManager)
        state.update {
            SyncStatus(
                on = false,
                lastSynced = it.lastSynced.takeUnless { clearLastSynced },
                problem = null,
                progress = null,
            )
        }
        save()
        SyncNotifications.Run.entries.forEach { notifications.progress(it, null) }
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
                        user.joinedLibrary(joined.key.id)?.let(::forgetEntry)
                        keepJoining(Joining(joined.key, joined.keyring.id, joined.passphraseKey.salt))
                        // Opened with a passphrase, not with the key kept here: it becomes this phone's.
                        if (tried != null && (kept == null || !joined.passphraseKey.sameAs(kept))) {
                            keys.adopt(tried, joined.passphraseKey)
                        }
                        SyncWork.schedule(workManager, settings(), ExistingPeriodicWorkPolicy.UPDATE)
                        state.update { it.copy(on = true, problem = null) }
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

    /**
     * Deletes this device's entry from a sync state started afresh, so the library's
     * devices don't list one that no longer syncs. Only tidying: an entry left behind
     * (offline, or already gone) does no harm.
     */
    private fun forgetEntry(file: String) {
        try {
            appData.delete(file)
        } catch (_: SourceException) {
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
     * device's batches, snapshots and packs, the device entries) and turns sync off here,
     * forgetting what this phone knew Drive held: the way out when the passphrase is lost.
     * Needs only the folder's grant, not the passphrase.
     * The choices on this phone stay; turning sync on again starts the library afresh with
     * a new passphrase, and other devices join it as new.
     *
     * Deleting can stop part-way (offline): what is left is deleted by calling again, and
     * a keyring left behind keeps sync off until then.
     */
    suspend fun deleteDriveData(): DeleteDriveData =
        withContext(Dispatchers.IO) {
            // Runs under way stop before their next file, rather than this waiting for them.
            cancel()
            CopyWork.cancel(workManager)
            copying.withLock {
                running.withLock {
                    deleteAll()
                }
            }
        }

    private fun deleteAll(): DeleteDriveData =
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
                if (appData.isEmpty()) DriveData.None else DriveData.Exists
            } catch (_: SourceException) {
                DriveData.Unknown
            }
        }

    /**
     * Syncs choices now when on; at most one run at a time, a second caller waits for the
     * first. Then queues copies of kept data ([copy]) when there are any to make. Each run
     * is logged ([reliability]) with [trigger]: "now" when the user asked, "open" when the
     * app opened ([opened]), "background".
     */
    suspend fun syncNow(trigger: String = "now"): SyncStatus =
        withContext(Dispatchers.IO) {
            running.withLock {
                val joining = joining() ?: return@withLock state.value.copy(on = false)
                val run = runs.incrementAndGet()
                val log = reliability.begin(Reliability.Work.Sync, trigger, foreground = false)
                var logged = false
                try {
                    var report: ChoiceSync.Report? = null
                    val problem =
                        try {
                            val keyring = checkKeyring(joining)
                            ChoiceSync(appData, joining.key, user, Build.MODEL.orEmpty(), clock)
                                .run(
                                    { done, total -> showProgress(SyncNotifications.Run.Choices, done, total) },
                                    stopped = { cancelledUpTo >= run },
                                ).also { report = it }
                                .let { keyring ?: problemOf(it.otherKey, it.damaged) }
                        } catch (e: SourceException) {
                            SyncProblem.Unreachable(e.error)
                        } catch (_: DriveFull) {
                            SyncProblem.DriveFull
                        }
                    val ran = report
                    val stopped = ran?.stopped == true
                    val on = joining() != null
                    state.update {
                        when {
                            // Cancelled: it didn't finish, so when it last did stays as it was.
                            stopped -> {
                                it.copy(on = on, progress = null)
                            }

                            ran == null -> {
                                it.copy(on = on, problem = problem, progress = null)
                            }

                            else -> {
                                SyncStatus(
                                    on = on,
                                    lastSynced = clock.instant(),
                                    problem = problem,
                                    progress = null,
                                )
                            }
                        }
                    }
                    save()
                    notifications.problem(state.value.problem)
                    logRun(log, problem, ran?.let { "${it.merged} in, ${it.published} out" }, stopped)
                    logged = true
                    if (ran != null && !stopped && on) requestCopies()
                    state.value
                } catch (e: CancellationException) {
                    if (!logged) log.finish(Reliability.Outcome.Stopped)
                    throw e
                } catch (e: Exception) {
                    if (!logged) log.finish(Reliability.Outcome.Failed, e.toString())
                    throw e
                } finally {
                    endProgress(SyncNotifications.Run.Choices)
                }
            }
        }

    /**
     * Queues a run of copies ([CopyWork]) when there are any to make: this device sends
     * its kept data (Also back up above choices), or other devices' packs wait. One queued
     * or running already is kept.
     */
    private fun requestCopies() {
        val settings = settings()
        if (settings.syncBackup != BackupLevel.Data || user.pendingPacks().isNotEmpty()) {
            CopyWork.request(workManager, settings)
        }
    }

    /**
     * One run of copies of kept data ([ContentSync]), from [CopyWork]: reads the packs other
     * devices left, then sends what Drive lacks as Also back up says, until [deadline] (a
     * background pass's), Cancel, the work being stopped, or background transfers no
     * longer being allowed. Choices sync runs meanwhile; [status] shows this run's
     * progress as it does a sync's.
     *
     * @return what is left: [Copied.Next.More] when time ran out with copies to make (not
     *   when the daily limit stopped it, which a later day's run goes on from).
     */
    suspend fun copy(deadline: Instant): Copied =
        withContext(Dispatchers.IO) {
            val work = coroutineContext.job
            copying.withLock {
                val joining = joining() ?: return@withLock Copied(Copied.Next.Done, received = 0)
                // Paused, off Wi-Fi or off the charger: a later sync queues it again.
                if (!transfersAllowed()) return@withLock Copied(Copied.Next.Done, received = 0)
                val run = runs.incrementAndGet()
                val cancelled = { cancelledUpTo >= run || !work.isActive }
                val timeUp = { !clock.instant().isBefore(deadline) }
                val log = reliability.begin(Reliability.Work.Sync, "copies", foreground = false)
                var logged = false
                try {
                    var report: ContentSync.Report? = null
                    val problem =
                        try {
                            val settings = settings()
                            ContentSync(appData, joining.key, user, backup, budget())
                                .run(
                                    settings.syncBackup,
                                    previews = settings.previewScope != PreviewScope.Opened,
                                    { done, total -> showProgress(SyncNotifications.Run.Copies, done, total) },
                                    stopped = { cancelled() || timeUp() || !transfersAllowed() },
                                ).also { report = it }
                                .let { problemOf(it.otherKey, it.damaged) }
                        } catch (e: SourceException) {
                            SyncProblem.Unreachable(e.error)
                        } catch (_: DriveFull) {
                            SyncProblem.DriveFull
                        }
                    val copies = report
                    // A problem found here stands until the next sync finds none.
                    state.update { it.copy(on = joining() != null, problem = problem ?: it.problem, progress = null) }
                    notifications.problem(state.value.problem)
                    val counts =
                        copies?.let {
                            "copies ${it.received} in, ${it.sent} out" +
                                if (it.budgetSpent) ", daily limit" else ""
                        }
                    val left = copies?.stopped == true && !cancelled() && timeUp()
                    logRun(log, problem, counts, stopped = copies?.stopped == true && !left, timeUp = left)
                    logged = true
                    val next =
                        when {
                            (problem as? SyncProblem.Unreachable)?.passes == true -> Copied.Next.Retry
                            left && transfersAllowed() -> Copied.Next.More
                            else -> Copied.Next.Done
                        }
                    Copied(next, received = copies?.received ?: 0)
                } catch (e: CancellationException) {
                    if (!logged) log.finish(Reliability.Outcome.Stopped)
                    throw e
                } catch (e: Exception) {
                    if (!logged) log.finish(Reliability.Outcome.Failed, e.toString())
                    throw e
                } finally {
                    endProgress(SyncNotifications.Run.Copies)
                }
            }
        }

    /**
     * Whether other devices' packs wait to be read while sync is on and Drive answers:
     * then a new device takes details from them rather than from originals.
     */
    fun packsWaiting(): Boolean =
        joining() != null && state.value.problem !is SyncProblem.Unreachable && user.pendingPacks().isNotEmpty()

    private fun showProgress(run: SyncNotifications.Run, done: Int, total: Int) {
        val progress = SyncProgress(done, total)
        state.update { it.copy(progress = progress) }
        notifications.progress(run, progress)
    }

    private fun endProgress(run: SyncNotifications.Run) {
        state.update { it.copy(progress = null) }
        notifications.progress(run, null)
    }

    /**
     * Stops the runs under way, choices and copies, before their next file or pack; what
     * they did stays. Runs started after this aren't affected.
     */
    fun cancel() {
        cancelledUpTo = runs.get()
    }

    /** One line for Recent runs: what came in and went out ([counts]), or what stopped it. */
    private fun logRun(
        run: Reliability.Run,
        problem: SyncProblem?,
        counts: String?,
        stopped: Boolean,
        timeUp: Boolean = false,
    ) {
        if (stopped) return run.finish(Reliability.Outcome.Stopped, counts)
        when (problem) {
            null -> {
                run.finish(if (timeUp) Reliability.Outcome.More else Reliability.Outcome.Done, counts)
            }

            is SyncProblem.Unreachable -> {
                run.finish(
                    if (problem.passes) Reliability.Outcome.Waiting else Reliability.Outcome.Failed,
                    listOfNotNull(problem.error.name, counts).joinToString(" · "),
                )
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
            ?: appData.list(Keyring.FILE).firstOrNull { it.name == Keyring.FILE }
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
                        .list(ChoiceSync.DEVICE_PREFIX)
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

    private fun problemOf(otherKey: Int, damaged: Int): SyncProblem? =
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

/** What a run of copies ([LibrarySync.copy]) did: contents put back from other devices' packs, and what comes [next]. */
data class Copied(val next: Next, val received: Int) {
    enum class Next {
        /** Nothing left now (or the daily limit reached): later syncs queue the next. */
        Done,

        /** Time ran out with copies left: a follow-up goes on. */
        More,

        /** Drive couldn't be reached for a reason that passes: retried with backoff. */
        Retry,
    }
}

/** How far a run is: choices files read from other devices, then packs read, then contents sent; [done] of [total]. */
data class SyncProgress(val done: Int, val total: Int)

sealed interface Devices {
    data class Listed(val devices: List<SyncDevice>) : Devices

    /** This phone has no leave for the hidden folder yet: it comes with turning sync on. */
    data object NoAccess : Devices

    data class Unreachable(val error: SourceError) : Devices
}

/** Why the last sync did not finish cleanly. */
sealed interface SyncProblem {
    /** Drive could not be reached or refused: [error] says why (signed out, offline). */
    data class Unreachable(val error: SourceError) : SyncProblem {
        /** Whether it passes on its own (offline, rate limited), so a later try may work. */
        val passes: Boolean get() = error == SourceError.Offline || error == SourceError.RateLimited
    }

    /** The user's Drive storage is full: this device's choices or copies couldn't be uploaded. */
    data object DriveFull : SyncProblem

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
