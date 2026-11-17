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
import `in`.onpy.lightview.engine.sync.AppData
import `in`.onpy.lightview.engine.sync.ChoiceSync
import `in`.onpy.lightview.engine.sync.ContentSync
import `in`.onpy.lightview.engine.sync.CopyIntent
import `in`.onpy.lightview.engine.sync.CopySync
import `in`.onpy.lightview.engine.sync.DeviceInfo
import `in`.onpy.lightview.engine.sync.DriveFull
import `in`.onpy.lightview.engine.sync.DriveSpace
import `in`.onpy.lightview.engine.sync.FileKind
import `in`.onpy.lightview.engine.sync.IntentKind
import `in`.onpy.lightview.engine.sync.IntentState
import `in`.onpy.lightview.engine.sync.Intents
import `in`.onpy.lightview.engine.sync.KeyIntent
import `in`.onpy.lightview.engine.sync.KeyProblem
import `in`.onpy.lightview.engine.sync.Keyring
import `in`.onpy.lightview.engine.sync.Logical
import `in`.onpy.lightview.engine.sync.Members
import `in`.onpy.lightview.engine.sync.Membership
import `in`.onpy.lightview.engine.sync.NewPassphrase
import `in`.onpy.lightview.engine.sync.PackView
import `in`.onpy.lightview.engine.sync.RecordedAppData
import `in`.onpy.lightview.engine.sync.SyncProblem
import `in`.onpy.lightview.engine.sync.SyncStore
import `in`.onpy.lightview.engine.sync.TurnOnRefusal
import `in`.onpy.lightview.engine.sync.Unlock
import `in`.onpy.lightview.engine.sync.UnlockKeys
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
 * **One salt per library.** After joining or starting, this phone's passphrase key is the
 * one the keyring is wrapped with (same salt), so each sync checks cheaply, with no
 * scrypt, how the keyring stands to it, before anything else ([Members.check]):
 * - wrapped with this phone's key: in step;
 * - unchanged since this phone last saw it, but this phone's passphrase changed since:
 *   the change was made here, so the data key is rotated under the new passphrase (or, on
 *   a keyring of version 1, the keyring wrapped again);
 * - a newer generation of the data key, from another member's rotation: taken from this
 *   phone's box with the new recovery key; with no box, [SyncProblem.KeyChanged] until the
 *   user enters the new recovery key, and nothing is written under the old key;
 * - otherwise another device changed the passphrase: [SyncProblem.PassphraseChanged] on
 *   every run until the user enters the new one ([turnOn] with it). Never overwritten.
 *
 * Once the keyring is at version 2, everything this phone writes is signed with its own key
 * and what others wrote is checked against the library's members.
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
    /** Asks the pipeline for choices once [Duration] has passed: a burst of changes goes in one batch. */
    private val askLater: (Duration) -> Unit,
    /** What the pipeline is doing, for how turning on goes. */
    private val pipeline: () -> StateFlow<PipelineStatus>,
    private val dailyLimit: () -> Wait.DailyLimit,
) {
    private val notifications = SyncNotifications(context)

    /**
     * [appData] for what the Unlock and Choices stages read: not counted against the daily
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

    /** The library's members and keys, kept here as they change. */
    private fun members() = Members(recorded, user, known, device(), clock, ::keepJoining)

    /**
     * Keeps the recovery key that came with [checked]'s generation of the data key (from a
     * rotation here or another member's box), if any, as this phone's, then marks it kept;
     * the membership to sync with. Without its passphrase it is kept as the key alone, and
     * the passphrase reads as unknown here. The membership holds it until then, so a crash
     * in between keeps it next time.
     */
    private fun adopt(members: Members, checked: Members.Checked): Membership {
        val new = checked.newPassphrase ?: return checked.membership
        if (keys.kept()?.sameAs(new.key) != true) {
            new.passphrase?.let { keys.adopt(it, new.key) } ?: keys.adoptKey(new.key)
        }
        return members.adopted(checked.membership)
    }

    /** Off here: the key forgotten, slices cancelled, nothing shown; [lastSynced] kept unless cleared. */
    private fun switchOff(clearLastSynced: Boolean) {
        cancel()
        store.delete()
        joined = null
        turningOn.cancel()
        requests.update { it.copy(choicesAt = null) }
        intents.clear()
        state.update {
            SyncStatus(
                on = false,
                lastSynced = it.lastSynced.takeUnless { clearLastSynced },
                problem = null,
            )
        }
        save()
        notifications.problem(null)
    }

    /** Turning on: asked for here, joined by the Unlock stage. */
    private val turningOn =
        Unlock(
            recorded,
            object : UnlockKeys {
                override fun kept() = keys.kept()

                // Read after the app's credential prompt; locked or unknown, the user is asked instead.
                override fun keptPassphrase() = (keys.passphrase() as? PassphraseRead.Known)?.passphrase

                override fun passphraseKnown() = keys.passphraseKnown()

                override fun adopt(passphrase: Passphrase, key: BackupKey) = keys.adopt(passphrase, key)
            },
        )

    private fun showTurningOn() = state.update { it.copy(turningOn = turningOn.state.value) }

    /**
     * Asks to join this device to the library's data on Drive, or to start it, and returns
     * at once: the pipeline's Unlock stage ([unlock]) reads the keyring and derives the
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
        turningOn.request(passphrase)
        showTurningOn()
        ask(StageId.Unlock)
        return TurnOn.Started
    }

    /**
     * How the turning on asked last ([turnOn]) ended, once it has: joined, or the recovery
     * key needed, or refused; or [TurnOn.Waiting] when the Unlock stage waits for the phone
     * (a pause, Wi-Fi), as the Sync now row then says.
     */
    suspend fun turnOnOutcome(): TurnOn =
        combine(turningOn.state, pipeline()) { asked, pipeline ->
            when (asked) {
                null -> {
                    TurnOn.Failed(SourceError.Unknown)
                }

                Unlock.State.Asked -> {
                    pipeline.stages.firstOrNull { it.id == StageId.Unlock }?.waiting?.let(
                        TurnOn::Waiting,
                    )
                }

                is Unlock.State.On -> {
                    TurnOn.Done(asked.ready.created)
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

    /**
     * The user's key intents, published ([Intents]): turning sync on ([turnOn]: the keyring
     * read and the passphrase's key derived; a recovery key needed holds it,
     * [Wait.NeedsPassphrase], until the user gives one), removing a device ([removeDevice])
     * and a new recovery key ([keyChanged]). Each stays until Drive shows it done, and is
     * tried again after a failure, which its intent records for the app to show.
     */
    val unlock =
        object : Pipeline.Stage {
            override val id = StageId.Unlock

            override suspend fun pending() =
                Pipeline.Pending(null).takeIf {
                    intents.pending().any { it is KeyIntent.TurnOn || joining() != null }
                }

            override suspend fun slice(keepGoing: () -> Boolean, progress: (Int, Int) -> Unit): Pipeline.Slice =
                running.withLock {
                    var slice: Pipeline.Slice = Pipeline.Slice.Done
                    for (intent in intents.pending()) {
                        val done =
                            when (intent) {
                                is KeyIntent.TurnOn -> join(intent)
                                is KeyIntent.Remove, is KeyIntent.ChangeKey -> publish(intent)
                            }
                        if (done != Pipeline.Slice.Done) slice = done
                    }
                    slice
                }
        }

    /** Turns sync on as [intent] asks: joins or starts the library; a recovery key needed holds it. */
    private fun join(intent: KeyIntent.TurnOn): Pipeline.Slice {
        when (turningOn.state.value) {
            is Unlock.State.NeedsKey -> {
                return Pipeline.Slice.Waiting(Wait.NeedsPassphrase)
            }

            // Asked before the process ended: tried again with what the intent holds.
            null -> {
                turningOn.request(intent.passphrase)
            }

            else -> {}
        }
        val settled =
            try {
                turningOn.join()
            } catch (e: SourceException) {
                intents.failed(intent.id, SyncProblem.Unreachable(e.error))
                return Pipeline.Slice.Problem(passes = true, "unlock: ${e.error.name}")
            } finally {
                showTurningOn()
            }
        return when (settled) {
            is Unlock.State.On -> {
                val joined = settled.ready
                user.joinedLibrary(joined.key.libraryId)?.let(::forgetEntry)
                keepJoining(Membership(joined.key, joined.keyring.id, joined.passphraseKey.salt))
                state.update { it.copy(on = true, problem = null) }
                save()
                intents.satisfied(intent.id)
                askChoices(Duration.ZERO)
                Pipeline.Slice.Done
            }

            is Unlock.State.NeedsKey -> {
                Pipeline.Slice.Waiting(Wait.NeedsPassphrase)
            }

            // Refused or failed for good: the outcome is the user's to see; nothing to try again.
            else -> {
                intents.satisfied(intent.id)
                Pipeline.Slice.Done
            }
        }
    }

    /**
     * Publishes a removal or a new recovery key ([intent]) to Drive; done once the keyring
     * holds it, else its failure is recorded on it and it is tried again on a later run.
     */
    private fun publish(intent: KeyIntent): Pipeline.Slice {
        val joining = joining() ?: return Pipeline.Slice.Done
        return try {
            val members = members()
            val checked =
                when (intent) {
                    is KeyIntent.Remove -> members.remove(joining, intent.stream, intent.newRecoveryKey)
                    else -> members.check(joining, keys.kept(), ::keptPassphrase)
                }
            adopt(members, checked)
            val problem = checked.problem?.let(::problemOf)
            if (problem == null) {
                intents.satisfied(intent.id)
                Pipeline.Slice.Done
            } else {
                intents.failed(intent.id, problem)
                sliceOf(problem)
            }
        } catch (e: SourceException) {
            SyncProblem.Unreachable(e.error).also { intents.failed(intent.id, it) }.let(::sliceOf)
        } catch (_: DriveFull) {
            SyncProblem.DriveFull.also { intents.failed(intent.id, it) }.let(::sliceOf)
        }
    }

    /** The user's asks not done yet, as the pipeline's status shows them. */
    fun intentStates(): List<IntentState> = intents.states()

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

    /**
     * This phone's recovery key was changed to [new] by the user (and is kept here already):
     * while sync is on, an intent makes it the library's ([unlock]).
     */
    fun keyChanged(new: NewPassphrase) {
        if (joining() == null) return
        intents.changeKey(new)
        ask(StageId.Unlock)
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
            // A slice under way stops before its next file, rather than this waiting for it.
            cancel()
            running.withLock {
                deleteAll()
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
        if (after.isZero) ask(StageId.Choices) else askLater(after)
    }

    /** Slices started after this aren't affected. */
    fun cancel() {
        cancelledUpTo = runs.get()
    }

    /** Whether choices are due: asked for and its time come, never synced, or not for [EVERY]. */
    private fun choicesDue(): Boolean {
        val now = clock.instant()
        val asked = requests.get().choicesAt
        val last = state.value.lastSynced
        return (asked != null && !asked.isAfter(now)) || last == null || Duration.between(last, now) >= EVERY
    }

    /** Choices in and out: other devices' batches merged, this device's published. */
    val choices =
        object : Pipeline.Stage {
            override val id = StageId.Choices

            override suspend fun pending() =
                Pipeline.Pending(null).takeIf {
                    joining() != null && (choicesDue() || intents.copyIntents().isNotEmpty())
                }

            override suspend fun slice(keepGoing: () -> Boolean, progress: (Int, Int) -> Unit): Pipeline.Slice =
                running.withLock {
                    val joining = joining() ?: return@withLock Pipeline.Slice.Done
                    val run = runs.incrementAndGet()
                    val asked = requests.get().choicesAt
                    var report: ChoiceSync.Report? = null
                    val problem =
                        try {
                            val members = members()
                            val checked = members.check(joining, keys.kept(), ::keptPassphrase)
                            val now = adopt(members, checked)
                            val keyring = checked.problem?.let(::problemOf)
                            if (checked.problem == KeyProblem.KeyChanged) {
                                // The key held is no longer the library's: nothing is written under it.
                                keyring
                            } else {
                                ChoiceSync(recorded, now.key, user, known, device(), clock, now.signer)
                                    .run(
                                        progress,
                                        stopped = { cancelledUpTo >= run || !keepGoing() },
                                    ).also { report = it }
                                    .let {
                                        keyring ?: it.rolledBack?.let(SyncProblem::Rollback)
                                            ?: SyncProblem.NeedsUpdate(device().name).takeIf { _ -> it.newerApp }
                                            ?: problemOf(it.otherKey, it.damaged)
                                    }.also { if (!(report?.stopped ?: true)) copyIntents(now) }
                            }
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
                            // Stopped: it didn't finish, so when it last did stays as it was.
                            stopped -> it.copy(on = on)

                            ran == null -> it.copy(on = on, problem = problem)

                            else -> SyncStatus(on, lastSynced = clock.instant(), problem)
                        }
                    }
                    save()
                    notifications.problem(state.value.problem)
                    when {
                        // Cancelled by the user: the next run goes on from there.
                        stopped && cancelledUpTo >= run -> {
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

            override suspend fun slice(keepGoing: () -> Boolean, progress: (Int, Int) -> Unit): Pipeline.Slice =
                copies(keepGoing) { contents, stopped ->
                    contents.fetch(previewsSince(), restoring(), progress = progress, stopped = stopped).also {
                        restoreFetched(contents)
                    }
                }
        }

    /** Ends the restore asked for ([restoreCopy]) once nothing of its copy is left to fetch. */
    private fun restoreFetched(contents: ContentSync) {
        val restoring = restoring()
        if (requests.get().restoreCopy != null &&
            contents.wanted(previewsSince(), restoring).none { it.id in restoring }
        ) {
            requests.update { it.copy(restoreCopy = null) }
        }
    }

    /** The items of the copy a restore asked for ([restoreCopy]): fetched for listed files whatever the preview scope. */
    private fun restoring(): Set<String> =
        requests
            .get()
            .restoreCopy
            ?.let(known::copyItems)
            ?.toSet()
            .orEmpty()

    /** The newest change per item wins, so nothing made since is undone. */
    fun restoreCopy(id: String): CopyAction = askCopy(id, intents::restore)

    /**
     * Makes the choices what dated copy [id] says, by new operations the Choices stage
     * writes ([UserData.revertTo]): they sync like any change, and can themselves be
     * reverted. Returns once asked.
     */
    fun revertChoices(id: String): CopyAction = askCopy(id, intents::revert)

    private fun askCopy(id: String, ask: (String) -> Long): CopyAction {
        joining() ?: return CopyAction.NotJoined
        Logical.parse(id)?.takeIf { it.kind == FileKind.Copy } ?: return CopyAction.NoSuchCopy
        ask(id)
        askChoices(Duration.ZERO)
        return CopyAction.Done
    }

    /**
     * Does the copy intents waiting ([restoreCopy], [revertChoices]) under [membership], in
     * the Choices stage; one whose copy can't be read now records why and is tried again.
     */
    private fun copyIntents(membership: Membership) {
        for (intent in intents.copyIntents()) {
            val logical = Logical.parse(intent.copy) ?: continue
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
                    requests.update { it.copy(restoreCopy = intent.copy) }
                    restoreFetched(contentSync(membership))
                    ask(StageId.Fetch)
                }

                is CopyIntent.Revert -> {
                    user.revertTo(copy.choices)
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

    val upload =
        object : Pipeline.Stage {
            override val id = StageId.Upload

            override suspend fun pending(): Pipeline.Pending? {
                val level = settings().syncBackup
                if (level == BackupLevel.Data || user.syncState().stream.isEmpty() || keyChanged()) return null
                val joining = joining() ?: return null
                return contentSync(joining).toUpload(level).takeIf { it > 0 }?.let { Pipeline.Pending(it) }
            }

            override suspend fun slice(keepGoing: () -> Boolean, progress: (Int, Int) -> Unit): Pipeline.Slice =
                copies(keepGoing) { contents, stopped ->
                    val level = settings().syncBackup
                    if (level == BackupLevel.Data) {
                        ContentSync.Report()
                    } else {
                        contents.upload(
                            level,
                            progress,
                            stopped,
                        )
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
        CopySync(appData, joining.key, user, known, backup, budget(), device(), clock, signer = joining.signer)

    /** Last of the stages, as the copy is the commit point of what they did. */
    val copy =
        object : Pipeline.Stage {
            override val id = StageId.Copy

            override suspend fun pending(): Pipeline.Pending? {
                if (user.syncState().stream.isEmpty() || keyChanged()) return null
                val joining = joining() ?: return null
                val due = copySync(joining).due(settings().backupEvery, requests.get().backupNow)
                return Pipeline.Pending(null).takeIf { due || known.journaled().isNotEmpty() }
            }

            override suspend fun slice(keepGoing: () -> Boolean, progress: (Int, Int) -> Unit): Pipeline.Slice =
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

    /** Whether the last check found the data key changed elsewhere: nothing is written under the old one. */
    private fun keyChanged(): Boolean = state.value.problem == SyncProblem.KeyChanged

    /** The passphrase, when it can be read now: a rotation sends it to the other members. */
    private fun keptPassphrase(): Passphrase? = (keys.passphrase() as? PassphraseRead.Known)?.passphrase

    /** What a keyring not in step means for the user. */
    private fun problemOf(problem: KeyProblem): SyncProblem =
        when (problem) {
            KeyProblem.Damaged -> SyncProblem.Damaged(1)
            KeyProblem.KeyChanged -> SyncProblem.KeyChanged
            KeyProblem.PassphraseChanged -> SyncProblem.PassphraseChanged
        }

    suspend fun devices(): Devices =
        withContext(Dispatchers.IO) {
            if (joining() == null) return@withContext Devices.NeedsKey
            val own = user.syncState().stream
            val now = clock.instant()
            val removing = intents.states().filter { it.kind == IntentKind.Remove }.associateBy { it.target }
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
                            removing = it.stream in removing,
                            removeProblem = removing[it.stream]?.problem,
                        )
                    }.sortedByDescending { it.lastSeen },
            )
        }

    /**
     * Removes device [stream] from the library, as the user asked from Devices: decided
     * here, published by the Unlock stage ([unlock]), which deletes its entry and dated
     * copies from Drive, so what only it kept is no longer kept. Once the library signs, the
     * data key goes on without it under a new recovery key, drawn here and kept as this
     * phone's at once, while the user's screen lock is fresh (the app asks first), and
     * returned to be shown; the other members take it with the new data key. Devices lists
     * the device as being removed until Drive shows it gone. Asked again while pending, the
     * same key is returned. Never this device (turning sync off is that).
     */
    suspend fun removeDevice(stream: String): RemoveDevice =
        withContext(Dispatchers.IO) {
            val joining = joining() ?: return@withContext RemoveDevice.NotJoined
            if (stream == user.syncState().stream) return@withContext RemoveDevice.ThisDevice
            // The removed device holds the recovery key too: a new one, drawn here, goes with the new key.
            val drawn =
                if (members().rotates(joining)) {
                    withContext(Dispatchers.Default) {
                        Passphrase.random().let { NewPassphrase(BackupKey.derive(it), it) }
                    }
                } else {
                    null
                }
            val key = intents.remove(stream, drawn)
            if (key != null && keys.kept()?.sameAs(key.key) != true) {
                key.passphrase?.let { keys.adopt(it, key.key) } ?: keys.adoptKey(key.key)
            }
            ask(StageId.Unlock)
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
            problem = null,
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

        val STALE: Duration = Duration.ofDays(90)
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
    /** Asked for: the pipeline's Unlock stage joins; [LibrarySync.turnOnOutcome] says how it ended. */
    data object Started : TurnOn

    /** Asked for, and the Unlock stage waits for the phone ([why]): it joins once it may run. */
    data class Waiting(val why: Wait) : TurnOn

    data class Done(val created: Boolean) : TurnOn

    data class NeedsPassphrase(val libraryExists: Boolean) : TurnOn

    data object WrongPassphrase : TurnOn

    data class Refused(val refusal: TurnOnRefusal) : TurnOn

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

/**
 * A device of the library: its [stream] (its ID), [name], when it was [lastSeen], whether
 * it is [thisDevice], whether it is [stale] (not seen for months; the user may remove it),
 * and whether the user asked to remove it ([removing]) and it isn't gone from Drive yet,
 * with why the last try failed ([removeProblem]; it is tried again).
 */
data class SyncDevice(
    val stream: String,
    val name: String,
    val lastSeen: Instant,
    val thisDevice: Boolean,
    val stale: Boolean,
    val removing: Boolean = false,
    val removeProblem: SyncProblem? = null,
)
