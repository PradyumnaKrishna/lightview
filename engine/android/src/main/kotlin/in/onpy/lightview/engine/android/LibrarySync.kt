// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.content.Context
import `in`.onpy.lightview.engine.backup.BackupKey
import `in`.onpy.lightview.engine.backup.BackupLevel
import `in`.onpy.lightview.engine.backup.LibraryBackup
import `in`.onpy.lightview.engine.backup.Passphrase
import `in`.onpy.lightview.engine.budget.DownloadBudget
import `in`.onpy.lightview.engine.pipeline.Pipeline
import `in`.onpy.lightview.engine.pipeline.PipelineStatus
import `in`.onpy.lightview.engine.pipeline.StageId
import `in`.onpy.lightview.engine.pipeline.Wait
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.store.Memo
import `in`.onpy.lightview.engine.sync.AppData
import `in`.onpy.lightview.engine.sync.ChoiceSync
import `in`.onpy.lightview.engine.sync.ContentSync
import `in`.onpy.lightview.engine.sync.CopyIntent
import `in`.onpy.lightview.engine.sync.CopySync
import `in`.onpy.lightview.engine.sync.Deletion
import `in`.onpy.lightview.engine.sync.DeviceInfo
import `in`.onpy.lightview.engine.sync.DriveFull
import `in`.onpy.lightview.engine.sync.DriveSpace
import `in`.onpy.lightview.engine.sync.FileKind
import `in`.onpy.lightview.engine.sync.IntentKind
import `in`.onpy.lightview.engine.sync.IntentState
import `in`.onpy.lightview.engine.sync.Intents
import `in`.onpy.lightview.engine.sync.KeyIntent
import `in`.onpy.lightview.engine.sync.Keys
import `in`.onpy.lightview.engine.sync.LocalKeys
import `in`.onpy.lightview.engine.sync.Logical
import `in`.onpy.lightview.engine.sync.Membership
import `in`.onpy.lightview.engine.sync.NewPassphrase
import `in`.onpy.lightview.engine.sync.PackView
import `in`.onpy.lightview.engine.sync.RecordedAppData
import `in`.onpy.lightview.engine.sync.Roster
import `in`.onpy.lightview.engine.sync.SyncProblem
import `in`.onpy.lightview.engine.sync.SyncStore
import `in`.onpy.lightview.engine.sync.TurnOnRefusal
import `in`.onpy.lightview.engine.sync.Unlock
import `in`.onpy.lightview.engine.user.UserData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONException
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicLong

/**
 * Keeps the user's choices the same on every device of the library, through Light View's
 * hidden folder in Drive ([ChoiceSync]), and copies of what each
 * device keeps there ([ContentSync]): every device takes the others' copies, and sends its
 * own as its Also back up setting says ([EngineSettings.syncBackup]). It is on while this
 * device keeps the library's data key (under the Keystore): [turnOn] joins or starts the
 * library's data, [turnOff] forgets the key and leaves the data on Drive.
 *
 * **The library's keys** are the pipeline's Keys stage's ([keysStage], [Keys]): it joins, takes
 * the head key epoch, and publishes the user's key intents
 * ([Intents]: Remove device, a new recovery key) as epochs; the head's recovery key becomes
 * this phone's. While this phone can't take the head ([SyncProblem.KeyChanged]: it was
 * removed, or the recovery key changed while it was away) nothing is written under the key
 * it holds, until the user enters the new recovery key ([turnOn] with it). Nor while the
 * library was deleted from Drive ([SyncProblem.LibraryDeleted], [SyncProblem.LibraryGone]),
 * until the user turns sync on again, which starts or joins another library. Before the
 * library has epochs, its keyring is checked as builds before epochs did.
 *
 * Once the library has epochs, everything this phone writes is signed with its own key and
 * what others wrote is checked against the library's members.
 *
 * Its work runs as three of the pipeline's stages: [choices] (in and out, a few KB, not
 * counted against the daily limit), [fetch] (other devices' packs) and [upload] (this
 * device's). It asks the pipeline for them ([ask]): soon after each change of choices, at
 * once on Sync now, when the app opens; choices are also due every few hours. Fetching and
 * uploading are bulk transfers under the gate's rules and the daily limit, both ways;
 * fetching never waits for the charger. Failures never stop browsing; they show in
 * [status] and, when only the user can fix them, as a notification.
 *
 * @param appData Drive's app data, over the `drive.appdata` token only.
 */
class LibrarySync internal constructor(
    private val context: Context,
    private val appData: AppData,
    private val user: UserData,
    private val known: SyncStore,
    private val device: () -> DeviceInfo,
    private val keys: BackupKeys,
    private val store: SecretStore,
    private val clock: Clock,
    private val settings: () -> EngineSettings,
    private val backup: LibraryBackup,
    /** The daily limit, which packs share with reads of originals. */
    private val budget: () -> DownloadBudget,
    /** The earliest capture time in the preview scope; [Long.MAX_VALUE] for none. */
    private val previewsSince: () -> Long,
    private val requests: PipelineRequests,
    /** Each user action writes an intent and asks for the stage that publishes it; none talks to Drive. */
    private val intents: Intents,
    /** Asks the pipeline for a stage's work, and for a run; see [LightViewEngine]. */
    private val ask: (StageId) -> Unit,
    /** Choices are asked later so a burst of changes goes in one batch. */
    private val askLater: (StageId, Duration) -> Unit,
    private val pipeline: () -> StateFlow<PipelineStatus>,
    private val dailyLimit: () -> Wait.DailyLimit,
) {
    private val notifications = SyncNotifications(context)

    /**
     * [appData] for what the Keys and Choices stages read: not counted against the daily
     * limit, but recorded in today's use, as every download is.
     */
    private val recorded = RecordedAppData(appData) { budget().record(it) }

    /** One sync slice, turn-on or delete at a time. */
    private val running = Mutex()

    private val runs = AtomicLong()

    /** Slices numbered up to this were cancelled ([cancel]): they stop before their next file; later ones run. */
    @Volatile private var cancelledUpTo = 0L

    /** Off until [start] reads what this phone keeps: building it does no I/O. */
    private val state = MutableStateFlow(SyncStatus(on = false, lastSynced = null, problem = null))

    /** Reads whether sync is on here and when it last finished; once, as the engine starts. Call on IO. */
    internal fun start() {
        // Left by early builds, which kept sync's state there before user.db did.
        context.deleteSharedPreferences("library_sync")
        keysProblem = SyncProblem.KeyChanged.takeIf { user.keyChanged }
        state.value = load()
    }

    val status: StateFlow<SyncStatus> = state.asStateFlow()

    /**
     * What this phone keeps while on ([Membership]), as one Keystore entry in no-backup
     * storage: the library's data keys, the keyring's Drive file and salt, and this device's
     * own signing and box keys. Decrypted once: read on every change of choices
     * ([requestSoon]) and every sync.
     */
    @Volatile private var joined: Membership? = null

    private fun joining(): Membership? =
        joined ?: try {
            store.load()?.let(Membership::decode)?.also { joined = it }
        } catch (_: JSONException) {
            // Kept by an early build (the data key alone): joined again on the next turn-on.
            null
        }

    private fun keepJoining(membership: Membership) {
        store.save(membership.encode())
        joined = membership
    }

    private val localKeys =
        object : LocalKeys {
            override fun membership() = joining()

            override fun keep(membership: Membership) = keepJoining(membership)

            override fun passphraseKey() = keys.kept()

            // Read after the app's credential prompt; locked or unknown, the user is asked instead.
            override fun passphrase() = (keys.passphrase() as? PassphraseRead.Known)?.passphrase

            override fun passphraseKnown() = keys.passphraseKnown()

            override fun adopt(recovery: NewPassphrase) {
                recovery.passphrase?.let { keys.adopt(it, recovery.key) } ?: keys.adoptKey(recovery.key)
            }
        }

    /** The library's keys: the Keys stage's work. */
    private val keyStage = Keys(recorded, user, known, device, clock, localKeys, intents)

    /**
     * Asked at every step, and each verifies every epoch's signature, so it is memoised on the
     * epochs read and the membership.
     */
    private fun roster(membership: Membership): Roster? =
        if (membership.head == null) keyStage.roster(membership) else rosters[known.epochChanges.count to membership]

    private val rosters = Memo<Pair<Long, Membership>, Roster?> { (_, membership) -> keyStage.roster(membership) }

    /**
     * What the last Keys stage (or Choices, meeting the library's mark of deletion) found that
     * keeps this phone from syncing as it should; null when nothing. Whether it was
     * [SyncProblem.KeyChanged] is kept ([UserData.keyChanged]), so after a restart Upload and
     * Copy still write nothing under the old key; a deleted library is found again by the
     * Keys stage's first run in each process, before them. A change to the keys the Choices
     * stage met and the Keys stage hasn't taken ([SyncStore.keysDue]) stops writes too
     * ([stopped]).
     */
    @Volatile private var keysProblem: SyncProblem? = null

    /** Records what the Keys stage found ([keysProblem]), keeping whether the key changed. */
    private fun keysFound(problem: SyncProblem?) {
        keysProblem = problem
        val changed = problem == SyncProblem.KeyChanged
        if (user.keyChanged != changed) user.keyChanged = changed
    }

    /** It runs once in each process, then every [EVERY]; while the key changed elsewhere, choices are due from then. */
    @Volatile private var keysRanAt: Instant? = null

    private val turnOnWait = MutableStateFlow<Wait?>(null)

    /**
     * Called holding [running], so a slice under way (a Keys stage keeping what it joined) ends
     * first and can't turn sync back on.
     */
    private fun switchOff(clearLastSynced: Boolean) {
        cancel()
        store.delete()
        joined = null
        keysFound(null)
        turningOn.cancel()
        turnOnWait.value = null
        requests.update { it.copy(choicesAt = null, backupNow = false, restoreCopies = emptySet()) }
        intents.clear()
        state.update {
            SyncStatus(
                on = false,
                lastSynced = it.lastSynced.takeUnless { clearLastSynced },
                problem = null,
                keyReplaced = it.keyReplaced,
            )
        }
        save()
        notifications.problem(null)
    }

    private val turningOn = Unlock()

    private fun showTurningOn() = state.update { it.copy(turningOn = turningOn.state.value) }

    /**
     * Asks to join this device to the library's data on Drive, or to start it, and returns
     * at once: the pipeline's Keys stage ([keysStage]) reads the library's keys and derives the
     * passphrase's key, which takes seconds, and [status] says how it goes
     * ([SyncStatus.turningOn]); [turnOnOutcome] waits for it. Needs the user's leave for
     * the hidden folder first ([DriveAccess.allowAppData]); the boundary checked the
     * passphrase's form.
     *
     * A library is started only with a passphrase the user was shown and is kept here
     * ([BackupKeys.passphrase]); otherwise the outcome asks the app to make one first.
     * Joining uses this phone's key when the keyring was wrapped with it, else [passphrase]
     * or the one kept here. The passphrase that opens the library becomes this phone's,
     * kept with the library's salt, so it is the one shown and used for backups from now on.
     */
    fun turnOn(passphrase: Passphrase?): TurnOn {
        intents.turnOn(passphrase)
        turnOnWait.value = null
        turningOn.request()
        showTurningOn()
        ask(StageId.Keys)
        return TurnOn.Started
    }

    suspend fun turnOnOutcome(): TurnOn =
        withTimeoutOrNull(OUTCOME_WAIT.toMillis()) {
            combine(turningOn.state, pipeline(), turnOnWait) { asked, pipeline, unreached ->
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
                            TurnOn.NeedsPassphrase(
                                asked.libraryExists,
                            )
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

    /**
     * The library's keys ([Keys]): turning sync on ([turnOn]: the library read and the
     * recovery key's key derived; a recovery key needed holds it, [Wait.NeedsPassphrase],
     * until the user gives one), the head epoch taken, and the user's key intents
     * published: removing a device ([removeDevice]) and a new recovery key ([keyChanged]);
     * and deleting Drive's data ([deleteDriveData]), with sync off, a slice at a time, the
     * files left as its pending count. Each intent stays until Drive shows it done, and is
     * tried again after a failure, which it records for the app to show.
     *
     * Runs once in each process before the other stages (so a restarted one meets a mark of
     * deletion before writing), for its intents, when the Choices stage met a change to the
     * keys ([SyncStore.keysDue], which it then asks for the Choices stage again), and every
     * [EVERY]; not before every sync of choices.
     */
    val keysStage =
        object : Pipeline.Stage {
            override val id = StageId.Keys

            override suspend fun pending(): Pipeline.Pending? {
                val wanted = intents.pending()
                // Deleting Drive's data: the files left, as its last slice counted them.
                if (wanted.any { it is KeyIntent.DeleteAll }) return Pipeline.Pending(deleteLeft)
                val ran = keysRanAt
                return Pipeline.Pending(null).takeIf {
                    wanted.any { it is KeyIntent.TurnOn } ||
                        (
                            joining() != null &&
                                (
                                    wanted.isNotEmpty() || known.keysDue || ran == null ||
                                        Duration.between(ran, clock.instant()) >= EVERY
                                )
                        )
                }
            }

            override suspend fun later() = intents.nextTry(KEY_INTENTS)

            override suspend fun slice(keepGoing: () -> Boolean): Pipeline.Slice =
                running.withLock {
                    // Paused or out of time: one run of the Keys stage is never cut part-way.
                    if (!keepGoing()) return@withLock Pipeline.Slice.More
                    val asked = turningOn.state.value
                    // Asked before the process ended: tried again with what the intent holds.
                    if (asked == null && intents.pending().any { it is KeyIntent.TurnOn }) turningOn.request()
                    keysRanAt = clock.instant()
                    val changed = known.keysDue
                    val report =
                        try {
                            keyStage.run(join = asked !is Unlock.State.NeedsKey, keepGoing = keepGoing)
                        } catch (e: SourceException) {
                            val problem = SyncProblem.Unreachable(e.error)
                            val pending = intents.pending()
                            pending.forEach { intents.failed(it.id, problem) }
                            turnOnUnreached(pending, problem)
                            return@withLock sliceOf(problem)
                        } catch (_: DriveFull) {
                            intents.pending().forEach { intents.failed(it.id, SyncProblem.DriveFull) }
                            return@withLock sliceOf(SyncProblem.DriveFull)
                        }
                    report.turnOn?.let {
                        turningOn.settle(it)
                        showTurningOn()
                    }
                    if (report.turnOn is Unlock.State.On) {
                        state.update { it.copy(on = true, problem = null) }
                        save()
                        askChoices(Duration.ZERO)
                    }
                    keysFound(report.problem)
                    // The change the Choices stage stopped for is taken: it goes on.
                    if (changed) ask(StageId.Choices)
                    if (report.keyReplaced) {
                        keys.markReplaced(true)
                        state.update { it.copy(keyReplaced = true) }
                    }
                    report.problem?.let { problem ->
                        state.update { it.copy(problem = problem) }
                        notifications.problem(problem)
                    }
                    deleteLeft = report.deleting
                    when {
                        // Stopped part-way: goes on from a new listing.
                        report.deleting != null -> Pipeline.Slice.More

                        turningOn.state.value is Unlock.State.NeedsKey -> Pipeline.Slice.Waiting(Wait.NeedsPassphrase)

                        else -> sliceOf(report.problem)
                    }
                }
        }

    @Volatile private var deleteLeft: Int? = null

    /**
     * A turn-on asked for ([turnOn]) found Drive unreachable: for now (offline, rate
     * limited), it waits for its intent's backoff, as [turnOnOutcome] then says; otherwise it
     * failed, and isn't tried again behind the user's back.
     */
    private fun turnOnUnreached(pending: List<KeyIntent>, problem: SyncProblem.Unreachable) {
        val intent = pending.filterIsInstance<KeyIntent.TurnOn>().lastOrNull() ?: return
        if (turningOn.state.value != Unlock.State.Asked) return
        if (problem.passes) {
            turnOnWait.value = Wait.Offline
        } else {
            intents.satisfied(intent.id)
            turningOn.settle(Unlock.State.Failed(problem.error))
            showTurningOn()
        }
    }

    /** The user's asks not done yet, as the pipeline's status shows them. */
    fun intentStates(): List<IntentState> = intents.states()

    fun cancelIntent(id: Long): Boolean {
        val kind = intents.states().firstOrNull { it.id == id }?.kind ?: return false
        if (!intents.cancel(id)) return false
        ask(if (kind in COPY_INTENTS) StageId.Choices else StageId.Keys)
        return true
    }

    fun keyChanged(new: NewPassphrase) {
        state.update { it.copy(keyReplaced = false) }
        if (joining() == null) return
        intents.changeKey(new, user.clockNow())
        ask(StageId.Keys)
    }

    fun keyShown() {
        if (!state.value.keyReplaced) return
        keys.markReplaced(false)
        state.update { it.copy(keyReplaced = false) }
    }

    suspend fun turnOff() =
        withContext(Dispatchers.IO) {
            // A slice under way stops before its next file; a Keys stage ends first.
            cancel()
            running.withLock { switchOff(clearLastSynced = false) }
        }

    /**
     * Asks to delete everything Light View keeps in Drive's hidden folder (the keyring, every
     * device's batches, snapshots and packs, the device entries), and returns at once: the
     * way out when the passphrase is lost. Sync turns off here now, its other asks and
     * requests dropped, and the Keys stage marks the library deleted ([Deletion]) and deletes
     * the rest in the background ([KeyIntent.DeleteAll]), going on after a stop, with the
     * files left in the pipeline's status and the ask among its intents. Needs only the
     * folder's grant, not the passphrase. The choices on this phone stay; turning sync on
     * meanwhile waits for it, then starts a new library, and other devices join it as new.
     *
     * Refused, with nothing changed, while a device seen in the last 30 days runs a build
     * that doesn't read the mark ([Deletion.holdingBack]): it would put the library back.
     */
    suspend fun deleteDriveData(): DeleteDriveData =
        withContext(Dispatchers.IO) {
            // A slice under way stops before its next file, rather than this waiting for it.
            cancel()
            running.withLock {
                Deletion.holdingBack(known, user.syncState().stream, clock.instant())?.let {
                    return@withLock DeleteDriveData.NeedsUpdate(it.name)
                }
                val library = joining()?.key?.libraryId
                switchOff(clearLastSynced = true)
                intents.deleteAll(library)
                deleteLeft = null
                ask(StageId.Keys)
                DeleteDriveData.Started
            }
        }

    /** Not within [OPENED_AGAIN] of the last sync, so switching apps doesn't sync each time. */
    fun opened() {
        if (joining() == null) return
        val last = state.value.lastSynced
        if (last != null && Duration.between(last, clock.instant()) < OPENED_AGAIN) return
        askChoices(Duration.ZERO)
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

    suspend fun driveSpace(): DriveSpace? =
        withContext(Dispatchers.IO) {
            try {
                DriveSpace.measure(appData, joining()?.key, known)
            } catch (_: SourceException) {
                null
            }
        }

    /**
     * Asks for a sync of choices now, then of copies, as the pipeline runs them (Sync now);
     * returns at once with the status now, and [status] follows the run. While the library
     * is paused nothing runs: the app offers Resume instead.
     */
    fun syncNow(): SyncStatus {
        if (joining() != null) askChoices(Duration.ZERO)
        return state.value
    }

    fun requestSoon() {
        if (joining() != null) askChoices(SOON)
    }

    private fun askChoices(after: Duration) {
        requests.update { it.copy(choicesAt = clock.instant().plus(after)) }
        if (after.isZero) ask(StageId.Choices) else askLater(StageId.Choices, after)
    }

    /** Slices started after this aren't affected. */
    fun cancel() {
        cancelledUpTo = runs.get()
    }

    /**
     * While writes are stopped no sync finishes, so [EVERY] counts from the last Keys run: Drive is
     * asked again every few hours, not at every step.
     */
    private fun choicesDue(): Boolean {
        val now = clock.instant()
        val asked = requests.get().choicesAt
        val last = (if (stopped()) keysRanAt else null) ?: state.value.lastSynced
        return (asked != null && !asked.isAfter(now)) || last == null || Duration.between(last, now) >= EVERY
    }

    /** A run ending first comes back then. */
    private fun choicesLater(): Instant? = requests.get().choicesAt?.takeIf { it.isAfter(clock.instant()) }

    /** Not while writes are stopped, as no copy opens. */
    private fun copyIntentsDue(): Boolean = !stopped() && intents.copyIntents().isNotEmpty()

    /**
     * Meeting a change to the keys, it publishes nothing and asks for the Keys stage, which asks
     * for it again once it has taken the change.
     */
    val choices =
        object : Pipeline.Stage {
            override val id = StageId.Choices

            override suspend fun pending() =
                Pipeline.Pending(null).takeIf { joining() != null && (choicesDue() || copyIntentsDue()) }

            override suspend fun later() =
                joining()?.let { listOfNotNull(intents.nextTry(COPY_INTENTS), choicesLater()).minOrNull() }

            override suspend fun slice(keepGoing: () -> Boolean): Pipeline.Slice =
                running.withLock {
                    val joining = joining() ?: return@withLock Pipeline.Slice.Done
                    val run = runs.incrementAndGet()
                    val asked = requests.get().choicesAt
                    var report: ChoiceSync.Report? = null
                    val problem =
                        try {
                            val keyring = keysProblem
                            if (keyring?.stopsWrites == true) {
                                // The key held is no longer the library's, or the library is gone: nothing is written.
                                keyring
                            } else {
                                ChoiceSync(
                                    recorded,
                                    joining.key,
                                    user,
                                    known,
                                    device(),
                                    clock,
                                    joining.signer,
                                    roster(joining),
                                    joining.head,
                                ).run(stopped = { cancelledUpTo >= run || !keepGoing() })
                                    .also { report = it }
                                    .let {
                                        it.deleted?.let { d -> SyncProblem.LibraryDeleted(d.device, d.at) }
                                            ?: keyring
                                            ?: it.rolledBack?.let(SyncProblem::Rollback)
                                            ?: SyncProblem.NeedsUpdate(device().name).takeIf { _ -> it.newerApp }
                                            ?: problemOf(it.otherKey, it.damaged)
                                    }.also {
                                        // Not in a library marked deleted: no copy of it is restored.
                                        if (report?.stopped == false && report?.deleted == null && !known.keysDue) {
                                            copyIntents(joining)
                                        }
                                    }
                            }
                        } catch (e: SourceException) {
                            SyncProblem.Unreachable(e.error)
                        } catch (_: DriveFull) {
                            SyncProblem.DriveFull
                        }
                    val ran = report
                    if (ran?.deleted != null) keysFound(problem)
                    if (ran?.keysDue == true) ask(StageId.Keys)
                    // Stopped, or for the Keys stage: it didn't finish.
                    val stopped = ran?.stopped == true || ran?.keysDue == true
                    val on = joining() != null
                    state.update {
                        when {
                            // Stopped: it didn't finish, so when it last did stays as it was.
                            stopped -> it.copy(on = on)

                            ran == null || ran.deleted != null -> it.copy(on = on, problem = problem)

                            else -> SyncStatus(on, lastSynced = clock.instant(), problem, keyReplaced = it.keyReplaced)
                        }
                    }
                    save()
                    notifications.problem(state.value.problem)
                    when {
                        // Cancelled by the user: the next run goes on from there. Or set aside
                        // for the Keys stage, which asks for it again, so it doesn't spin while
                        // the Keys stage can't run.
                        stopped && (cancelledUpTo >= run || ran?.keysDue == true) -> {
                            Pipeline.Slice.Done
                        }

                        stopped -> {
                            Pipeline.Slice.More
                        }

                        else -> {
                            // This ask is answered; one made since stays.
                            requests.update { if (it.choicesAt == asked) it.copy(choicesAt = null) else it }
                            sliceOf(problem)
                        }
                    }
                }
        }

    /**
     * What this device keeps that Drive carries and it lacks, by range reads of packs: a new
     * device takes details (and previews in its scope) from Drive rather than from
     * originals. Never waits for the charger.
     */
    val fetch =
        object : Pipeline.Stage {
            override val id = StageId.Fetch

            override suspend fun pending(): Pipeline.Pending? {
                if (user.syncState().stream.isEmpty()) return null
                val joining = joining() ?: return null
                val wanted = contentSync(joining).wanted(previewsSince(), restoring())
                return wanted.size.takeIf { it > 0 }?.let { Pipeline.Pending(it) }
            }

            override suspend fun slice(keepGoing: () -> Boolean): Pipeline.Slice =
                copies(keepGoing) { contents, stopped ->
                    contents.fetch(previewsSince(), restoring(), stopped = stopped).also {
                        restoreFetched(contents)
                    }
                }
        }

    private fun restoreFetched(contents: ContentSync) {
        val asked = requests.get().restoreCopies
        if (asked.isEmpty()) return
        val wanted = contents.wanted(previewsSince(), restoring()).mapTo(mutableSetOf()) { it.id }
        val done = asked.filterTo(mutableSetOf()) { copy -> known.copyItems(copy).orEmpty().none { it in wanted } }
        if (done.isNotEmpty()) requests.update { it.copy(restoreCopies = it.restoreCopies - done) }
    }

    private fun restoring(): Set<String> =
        requests
            .get()
            .restoreCopies
            .flatMapTo(mutableSetOf()) { known.copyItems(it).orEmpty() }

    /** The newest change per item wins, so nothing made since is undone. */
    fun restoreCopy(id: String): CopyAction = askCopy(id, intents::restore)

    /**
     * By new operations, so they sync like any change and can themselves be reverted; a change made
     * before the stage runs still wins.
     */
    fun revertChoices(id: String): CopyAction = askCopy(id) { intents.revert(it, user.clockNow()) }

    private fun askCopy(id: String, ask: (String) -> Long): CopyAction {
        joining() ?: return CopyAction.NotJoined
        Logical.parse(id)?.takeIf { it.kind == FileKind.Copy } ?: return CopyAction.NoSuchCopy
        ask(id)
        askChoices(Duration.ZERO)
        return CopyAction.Done
    }

    private fun copyIntents(membership: Membership) {
        for (intent in intents.copyIntents()) {
            val logical = Logical.parse(intent.copy)
            if (logical == null) {
                intents.failed(intent.id, SyncProblem.Damaged(1))
                continue
            }
            val copy =
                try {
                    copySync(membership).read(logical)
                } catch (e: SourceException) {
                    intents.failed(intent.id, SyncProblem.Unreachable(e.error))
                    continue
                }
            if (copy == null) {
                intents.failed(intent.id, SyncProblem.Damaged(1))
                continue
            }
            known.sawCopy(logical.name, copy.items)
            when (intent) {
                is CopyIntent.Restore -> {
                    user.mergeLog(copy.choices, synced = true)
                    requests.update { it.copy(restoreCopies = it.restoreCopies + intent.copy) }
                    restoreFetched(contentSync(membership))
                    ask(StageId.Fetch)
                }

                is CopyIntent.Revert -> {
                    user.revertTo(copy.choices, intent.asOf ?: user.clockNow())
                    askChoices(SOON)
                }
            }
            intents.satisfied(intent.id)
        }
    }

    fun covered(): Set<String> {
        if (user.syncState().stream.isEmpty()) return emptySet()
        return joining()?.let { contentSync(it).covered() }.orEmpty()
    }

    /**
     * Asks for the Choices stage first when this device's view of Drive's packs is old
     * ([PackView.stale]): before Upload packs, or Details reads originals, another device may
     * have packed the same content. True when it asked: the stage ends its slice, Choices
     * runs before it (an earlier stage asked for), and it goes on with a fresh view. False
     * while there is no view to bring up to date (not joined, no stream yet), or Choices
     * would write nothing ([stopped]).
     */
    fun freshen(): Boolean {
        if (joining() == null || user.syncState().stream.isEmpty() || stopped()) return false
        if (!packView.stale(state.value.lastSynced, clock.instant())) return false
        askChoices(Duration.ZERO)
        return true
    }

    val upload =
        object : Pipeline.Stage {
            override val id = StageId.Upload

            override suspend fun pending(): Pipeline.Pending? {
                val level = settings().syncBackup
                if (level == BackupLevel.Data || user.syncState().stream.isEmpty() || stopped()) return null
                val joining = joining() ?: return null
                return contentSync(joining).toUpload(level).takeIf { it > 0 }?.let { Pipeline.Pending(it) }
            }

            override suspend fun slice(keepGoing: () -> Boolean): Pipeline.Slice {
                // Packing by an old view may send what another device just sent.
                if (freshen()) return Pipeline.Slice.More
                return copies(keepGoing) { contents, stopped ->
                    val level = settings().syncBackup
                    if (level == BackupLevel.Data) {
                        ContentSync.Report()
                    } else {
                        contents.upload(level, stopped)
                    }
                }
            }
        }

    private fun contentSync(joining: Membership) =
        ContentSync(
            appData,
            joining.key,
            user,
            known,
            backup,
            budget(),
            clock,
            view = packView,
            signer = joining.signer,
        )

    private val packView = PackView(known, backup)

    private fun copySync(joining: Membership) =
        CopySync(
            appData,
            joining.key,
            user,
            known,
            backup,
            budget(),
            device(),
            clock,
            signer = joining.signer,
            roster = roster(joining),
            head = joining.head,
        )

    /** Last of the stages, as the copy is the commit point of what they did. */
    val copy =
        object : Pipeline.Stage {
            override val id = StageId.Copy

            override suspend fun pending(): Pipeline.Pending? {
                if (user.syncState().stream.isEmpty() || stopped()) return null
                val joining = joining() ?: return null
                val due = copySync(joining).due(settings().backupEvery, requests.get().backupNow)
                return Pipeline.Pending(null).takeIf { due || known.journaled().isNotEmpty() }
            }

            override suspend fun slice(keepGoing: () -> Boolean): Pipeline.Slice =
                running.withLock {
                    val joining = joining() ?: return@withLock Pipeline.Slice.Done
                    val asked = requests.get().backupNow
                    val problem =
                        try {
                            val copies = copySync(joining)
                            copies.finishDeletes()
                            if (!copies.due(settings().backupEvery, asked)) return@withLock Pipeline.Slice.Done
                            when (val outcome = copies.commit(settings().syncBackup)) {
                                is CopySync.Outcome.Committed -> {
                                    requests.update { it.copy(backupNow = false) }
                                    null
                                }

                                CopySync.Outcome.BudgetSpent -> {
                                    return@withLock Pipeline.Slice.Waiting(dailyLimit())
                                }

                                CopySync.Outcome.Damaged -> {
                                    SyncProblem.Damaged(1)
                                }

                                is CopySync.Outcome.HeldBack -> {
                                    SyncProblem.NeedsUpdate(outcome.device)
                                }
                            }
                        } catch (e: SourceException) {
                            SyncProblem.Unreachable(e.error)
                        } catch (_: DriveFull) {
                            SyncProblem.DriveFull
                        }
                    state.update { it.copy(problem = problem ?: it.problem) }
                    notifications.problem(state.value.problem)
                    sliceOf(problem)
                }
        }

    fun backUpNow() {
        if (joining() == null) return
        requests.update { it.copy(backupNow = true) }
        ask(StageId.Copy)
    }

    fun copies(): List<SyncCopy> {
        val own = user.syncState().stream
        return known
            .peers()
            .flatMap { peer ->
                peer.entry
                    ?.copies
                    .orEmpty()
                    .map {
                        SyncCopy(
                            Logical.copy(peer.stream, it.seq).name,
                            it.at,
                            peer.name,
                            it.level,
                            it.bytes,
                            peer.stream == own,
                        )
                    }
            }.sortedByDescending { it.at }
    }

    private suspend fun copies(
        keepGoing: () -> Boolean,
        copy: (ContentSync, stopped: () -> Boolean) -> ContentSync.Report,
    ): Pipeline.Slice =
        running.withLock {
            val joining = joining() ?: return@withLock Pipeline.Slice.Done
            val run = runs.incrementAndGet()
            var report: ContentSync.Report? = null
            val problem =
                try {
                    copy(contentSync(joining)) { cancelledUpTo >= run || !keepGoing() }
                        .also { report = it }
                        .let { it.heldBack?.let(SyncProblem::NeedsUpdate) ?: problemOf(0, it.damaged) }
                } catch (e: SourceException) {
                    SyncProblem.Unreachable(e.error)
                } catch (_: DriveFull) {
                    SyncProblem.DriveFull
                }
            // A problem found here stands until the next sync finds none.
            state.update { it.copy(on = joining() != null, problem = problem ?: it.problem) }
            notifications.problem(state.value.problem)
            val copied = report
            when {
                copied?.stopped == true -> if (cancelledUpTo >= run) Pipeline.Slice.Done else Pipeline.Slice.More
                copied?.budgetSpent == true -> Pipeline.Slice.Waiting(dailyLimit())
                else -> sliceOf(problem)
            }
        }

    private fun sliceOf(problem: SyncProblem?): Pipeline.Slice =
        when (problem) {
            null -> Pipeline.Slice.Done
            is SyncProblem.Unreachable -> Pipeline.Slice.Problem(problem.passes, "sync: ${problem.error.name}")
            else -> Pipeline.Slice.Problem(passes = false, "sync: ${problem::class.simpleName}")
        }

    /**
     * Whether the Keys stage found the data key changed elsewhere, or the library deleted from
     * Drive ([SyncProblem.stopsWrites]), or the Choices stage met a change to the keys the
     * Keys stage hasn't taken yet ([SyncStore.keysDue]): nothing is written to it.
     */
    private fun stopped(): Boolean = keysProblem?.stopsWrites == true || known.keysDue

    suspend fun devices(): Devices =
        withContext(Dispatchers.IO) {
            if (joining() == null) return@withContext Devices.NeedsKey
            val own = user.syncState().stream
            val now = clock.instant()
            Devices.Listed(
                known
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
     * Removes device [stream] from the library, as the user asked from Devices: decided
     * here, published by the Keys stage ([keysStage]), which deletes its entry and dated
     * copies from Drive, so what only it kept is no longer kept. The data key goes on without
     * it under a new recovery key (before key epochs, once the library moves to them), drawn
     * here while the user's screen lock is fresh (the app asks first), kept with the intent
     * and returned to be shown; this phone and the other members take it once its epoch is the head. Devices lists
     * the device as being removed until Drive shows it gone. Asked again while pending, the
     * same key is returned. Never this device (turning sync off is that).
     */
    suspend fun removeDevice(stream: String): RemoveDevice =
        withContext(Dispatchers.IO) {
            joining() ?: return@withContext RemoveDevice.NotJoined
            if (stream == user.syncState().stream) return@withContext RemoveDevice.ThisDevice
            // The removed device holds the recovery key too: a new one, drawn here, goes with the
            // new key (before epochs, with the first epoch: the removal waits for it).
            val drawn =
                withContext(Dispatchers.Default) {
                    Passphrase.random().let { NewPassphrase(BackupKey.derive(it), it) }
                }
            // Shown now, kept in the intent; this phone takes it as its own only once the Keys
            // stage publishes it, so a removal cancelled after failing changes nothing.
            val key = intents.remove(stream, drawn, user.clockNow())
            ask(StageId.Keys)
            RemoveDevice.Removed(key?.passphrase)
        }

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
            problem = keysProblem,
            keyReplaced = keys.replaced(),
        )

    private fun save() {
        user.lastSynced = state.value.lastSynced
    }

    private companion object {
        /** Opening the app again within this brings nothing new often enough to sync. */
        val OPENED_AGAIN: Duration = Duration.ofMinutes(5)

        /** Other devices' changes arrive within this; the user's own go out within [SOON]. */
        val EVERY: Duration = Duration.ofHours(6)
        val SOON: Duration = Duration.ofSeconds(30)

        val OUTCOME_WAIT: Duration = Duration.ofMinutes(1)

        val STALE: Duration = Duration.ofDays(90)

        val KEY_INTENTS = setOf(IntentKind.TurnOn, IntentKind.Remove, IntentKind.ChangeKey, IntentKind.DeleteAll)
        val COPY_INTENTS = setOf(IntentKind.Restore, IntentKind.Revert)
    }
}

/**
 * Whether sync is [on], when it last finished ([lastSynced]), what went wrong in the last
 * sync. The run under way and how far it is are the pipeline's ([LightViewEngine.pipeline]).
 */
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

data class SyncCopy(
    val id: String,
    val at: Instant,
    val device: String,
    val level: BackupLevel,
    val bytes: Long,
    val thisDevice: Boolean,
)

sealed interface CopyAction {
    data object Done : CopyAction

    data object NotJoined : CopyAction

    data object NoSuchCopy : CopyAction

    data class Failed(val problem: SyncProblem) : CopyAction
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

/** What [LibrarySync.deleteDriveData] did. */
sealed interface DeleteDriveData {
    /** Asked for, and sync is off here: the Keys stage deletes in the background. */
    data object Started : DeleteDriveData

    /** Refused: [device], seen in the last 30 days, runs a build that would put the library back. */
    data class NeedsUpdate(val device: String) : DeleteDriveData
}

data class SyncDevice(
    val stream: String,
    val name: String,
    val lastSeen: Instant,
    val thisDevice: Boolean,
    val stale: Boolean,
)
