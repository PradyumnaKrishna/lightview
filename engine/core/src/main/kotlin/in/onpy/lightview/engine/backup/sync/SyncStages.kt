// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup.sync

import `in`.onpy.lightview.engine.backup.file.BackupLevel
import `in`.onpy.lightview.engine.backup.file.SyncItems
import `in`.onpy.lightview.engine.backup.keys.BackupKeys
import `in`.onpy.lightview.engine.backup.sync.crypto.Roster
import `in`.onpy.lightview.engine.backup.sync.epochs.Keys
import `in`.onpy.lightview.engine.backup.sync.format.ItemKind
import `in`.onpy.lightview.engine.backup.sync.space.AppData
import `in`.onpy.lightview.engine.backup.sync.space.DriveFull
import `in`.onpy.lightview.engine.backup.sync.space.RecordedAppData
import `in`.onpy.lightview.engine.backup.sync.state.IntentKind
import `in`.onpy.lightview.engine.backup.sync.state.Intents
import `in`.onpy.lightview.engine.backup.sync.state.KeyIntent
import `in`.onpy.lightview.engine.backup.sync.state.Membership
import `in`.onpy.lightview.engine.backup.sync.state.Milestone
import `in`.onpy.lightview.engine.backup.sync.state.SyncStore
import `in`.onpy.lightview.engine.common.Logger
import `in`.onpy.lightview.engine.common.Preference
import `in`.onpy.lightview.engine.data.choices.Choices
import `in`.onpy.lightview.engine.data.db.Memo
import `in`.onpy.lightview.engine.library.details.OtherDevices
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.work.Pipeline
import `in`.onpy.lightview.engine.work.PipelineRequests
import `in`.onpy.lightview.engine.work.StageId
import `in`.onpy.lightview.engine.work.Wait
import `in`.onpy.lightview.engine.work.WorkRequests
import `in`.onpy.lightview.engine.work.budget.DownloadBudget
import kotlinx.coroutines.flow.update
import java.time.Clock
import java.time.Duration
import java.time.Instant

internal class SyncEngines(
    val appData: AppData,
    val choices: Choices,
    private val store: SyncStore,
    private val syncItems: SyncItems,
    /** The daily limit, which packs share with reads of originals. */
    val budget: DownloadBudget,
    val device: DeviceInfoSource,
    private val clock: Clock,
) {
    /** Not counted against the daily limit, but recorded in today's use. */
    val recorded = RecordedAppData(appData) { budget.record(it) }

    private val packView = PackView(store, syncItems)

    fun choiceSync(joining: Membership, roster: Roster?) =
        ChoiceSync(recorded, joining.key, choices, store, device.info(), clock, joining.signer, roster, joining.head)

    fun contentSync(joining: Membership) =
        ContentSync(appData, joining.key, store, syncItems, budget, clock, view = packView, signer = joining.signer)

    fun copySync(joining: Membership, roster: Roster?) =
        CopySync(
            appData,
            joining.key,
            choices,
            store,
            syncItems,
            budget,
            device.info(),
            clock,
            signer = joining.signer,
            roster = roster,
            head = joining.head,
        )
}

/** What every stage and command of sync shares, with the one lock they take. */
internal class SyncShared(
    val store: SyncStore,
    val joined: JoinedLibrary,
    val state: SyncState,
    val engines: SyncEngines,
    val requests: PipelineRequests,
    val work: WorkRequests,
    val clock: Clock,
) {
    val lock = SyncLock()

    /** Asks [stage] for a command the user gave; Keys and Choices run through the pause this once. */
    fun askForUser(stage: StageId) {
        requests.update { it.lettingThrough(setOf(StageId.Keys, StageId.Choices), clock.instant()) }
        work.ask(stage)
    }

    fun askChoices(after: Duration) {
        val at = clock.instant().plus(after)
        requests.update { it.copy(choicesAt = at) }
        // Later, so a burst of changes goes in one batch; synced since, or asked again, this one is over.
        work.askLater(StageId.Choices, after) { requests.get().choicesAt == at }
    }

    suspend fun transfer(
        keepGoing: () -> Boolean,
        copy: (library: String, ContentSync, keepGoing: () -> Boolean) -> ContentSync.Report,
    ): Pipeline.Slice =
        lock.holding {
            val joining = joined.membership() ?: return@holding Pipeline.Slice.Done
            val run = lock.begin()
            var report: ContentSync.Report? = null
            val problem =
                reaching({
                    copy(joining.key.libraryId, engines.contentSync(joining)) {
                        lock.goesOn(run) && keepGoing() && !lock.yields()
                    }.also { report = it }
                        .let { problemOf(0, it.damaged) }
                }) { it }
            // A problem found here stands until the next sync finds none; one that stops writes, until it ends.
            state.status.update {
                it.copy(on = joined.membership() != null, problem = store.stop ?: problem ?: it.problem)
            }
            state.show()
            val copied = report
            when {
                copied?.stopped == true -> if (lock.cancelled(run)) Pipeline.Slice.Done else Pipeline.Slice.More
                copied?.budgetSpent == true -> Pipeline.Slice.Waiting(Wait.DailyLimit(engines.budget.resetsAt()))
                else -> sliceOf(problem)
            }
        }
}

/**
 * Runs once in each process before the other stages, when Choices met a change to the keys, and
 * every [EVERY]; not before every sync of choices.
 */
internal class KeysStage(
    private val shared: SyncShared,
    private val intents: Intents,
    private val backupKeys: BackupKeys,
) : Pipeline.Stage {
    override val id = StageId.Keys

    private val keys =
        Keys(shared.engines.recorded, shared.store, shared.engines.device, shared.clock, shared.joined, intents)

    /** It runs once in each process, then every [EVERY]; while the key changed elsewhere, choices are due from then. */
    @Volatile var ranAt: Instant? = null
        private set

    override suspend fun pending(): Pipeline.Pending? {
        val wanted = intents.pending()
        if (wanted.any { it is KeyIntent.DeleteAll }) return Pipeline.Pending(null)
        val ran = ranAt
        return Pipeline.Pending(null).takeIf {
            wanted.any { it is KeyIntent.TurnOn } ||
                (
                    shared.joined.membership() != null &&
                        (
                            wanted.isNotEmpty() || shared.store.keysDue || ran == null ||
                                Duration.between(ran, shared.clock.instant()) >= EVERY
                        )
                )
        }
    }

    override suspend fun later() = intents.nextTry()

    override suspend fun slice(keepGoing: () -> Boolean): Pipeline.Slice = slice(keepGoing, Pipeline.Progress.NONE)

    override suspend fun slice(keepGoing: () -> Boolean, progress: Pipeline.Progress): Pipeline.Slice =
        shared.lock.soon {
            // Paused or out of time: one run of the Keys stage is never cut part-way.
            if (!keepGoing()) return@soon Pipeline.Slice.More
            val asked = shared.state.turningOn.state.value
            // Asked before the process ended: tried again with what the intent holds.
            if (asked == null && intents.pending().any { it is KeyIntent.TurnOn }) shared.state.turningOn.request()
            val changed = shared.store.keysDue
            val deleting = intents.pending().any { it is KeyIntent.DeleteAll }
            val report =
                try {
                    reaching({
                        keys.run(
                            join = asked !is Unlock.State.NeedsKey,
                            keepGoing = keepGoing,
                            onDeleteLeft = { left ->
                                shared.state.deleteLeft = left
                                progress.left(left)
                            },
                        )
                    }) { problem ->
                        val pending = intents.pending()
                        pending.forEach { intents.failed(it.id, problem) }
                        (problem as? SyncProblem.Unreachable)?.let { turnOnUnreached(pending, it) }
                        return@soon sliceOf(problem)
                    }
                } finally {
                    // Once the run ended, whatever came of it: one under way hasn't run yet.
                    ranAt = shared.clock.instant()
                }
            report.turnOn?.let {
                shared.state.turningOn.settle(it)
                shared.state.showTurningOn()
            }
            val on = report.turnOn as? Unlock.State.On
            if (on != null) {
                // New to a library that exists: its collections are on their way.
                if (on.firstJoin) {
                    shared.joined.membership()?.let {
                        shared.store.await(it.key.libraryId, listOf(Milestone.CollectionsReady))
                    }
                }
                shared.state.status.update { it.copy(on = true, problem = null) }
                shared.state.save()
                shared.askChoices(Duration.ZERO)
            }
            shared.state.keysProblem = report.problem
            // The change the Choices stage stopped for is taken: it goes on. Still due
            // (the head can't be taken), it isn't asked, or each stage would ask the other.
            if (changed && !shared.store.keysDue) shared.work.ask(StageId.Choices)
            if (report.keyReplaced) {
                backupKeys.markReplaced(true)
                shared.state.status.update { it.copy(keyReplaced = true) }
            }
            report.problem?.let { problem ->
                shared.state.status.update { it.copy(problem = shared.store.stop ?: problem) }
                shared.state.show()
            }
            shared.state.deleteLeft = report.deleting
            // The deletion's intent goes once Drive holds nothing of Light View's: once.
            // One the user cancelled part-way stopped with files left.
            if (deleting && report.deleting == null && intents.states().none { it.kind == IntentKind.DeleteAll }) {
                shared.state.notices.deletedFromDrive()
            }
            when {
                // Stopped part-way: goes on from a new listing.
                report.deleting != null -> {
                    Pipeline.Slice.More
                }

                shared.state.turningOn.state.value is Unlock.State.NeedsKey -> {
                    Pipeline.Slice.Waiting(Wait.NeedsPassphrase)
                }

                else -> {
                    sliceOf(report.problem)
                }
            }
        }

    /**
     * Asked at every step, and each verifies every epoch's signature, so it is memoised on the
     * epochs read and the membership.
     */
    fun roster(membership: Membership): Roster? =
        if (membership.head == null) keys.roster(membership) else rosters[shared.store.epochChanges.count to membership]

    private val rosters = Memo<Pair<Long, Membership>, Roster?> { (_, membership) -> keys.roster(membership) }

    /**
     * A failure that passes waits for its intent's backoff; any other fails visibly, and isn't
     * tried again behind the user's back.
     */
    private fun turnOnUnreached(pending: List<KeyIntent>, problem: SyncProblem.Unreachable) {
        val intent = pending.filterIsInstance<KeyIntent.TurnOn>().lastOrNull() ?: return
        if (shared.state.turningOn.state.value != Unlock.State.Asked) return
        if (problem.passes) {
            shared.state.turnOnWait.value = Wait.Offline
        } else {
            intents.satisfied(intent.id)
            shared.state.turningOn.settle(Unlock.State.Failed(problem.error))
            shared.state.showTurningOn()
        }
    }
}

/**
 * Meeting a change to the keys, it publishes nothing and asks for the Keys stage, which asks
 * for it again once it has taken the change.
 */
internal class ChoicesStage(
    private val shared: SyncShared,
    private val keysStage: KeysStage,
    private val log: Logger,
) : Pipeline.Stage,
    OtherDevices {
    override val id = StageId.Choices

    override suspend fun pending() = Pipeline.Pending(null).takeIf { shared.joined.membership() != null && due() }

    /** A run ending first comes back then. */
    override suspend fun later(): Instant? {
        if (shared.joined.membership() == null) return null
        return shared.requests
            .get()
            .choicesAt
            ?.takeIf { it.isAfter(shared.clock.instant()) }
    }

    override suspend fun slice(keepGoing: () -> Boolean): Pipeline.Slice =
        shared.lock.soon {
            val joining = shared.joined.membership() ?: return@soon Pipeline.Slice.Done
            val run = shared.lock.begin()
            val asked = shared.requests.get().choicesAt
            val started = System.nanoTime()
            var report: ChoiceSync.Report? = null
            val problem =
                reaching({
                    shared.engines
                        .choiceSync(joining, keysStage.roster(joining))
                        .run(keepGoing = { shared.lock.goesOn(run) && keepGoing() })
                        .also { report = it }
                        .let {
                            it.stop
                                ?: shared.state.keysProblem
                                ?: it.rolledBack?.let(SyncProblem::Rollback)
                                ?: SyncProblem
                                    .NeedsUpdate(
                                        shared.engines.device
                                            .info()
                                            .name,
                                    ).takeIf { _ ->
                                        it.newerApp
                                    }
                                ?: problemOf(it.otherKey, it.damaged)
                        }
                }) { it }
            val ran = report
            // What a run read, so a slow first sync shows on what (counts only, no names).
            ran?.takeIf { it.read.isNotEmpty() }?.let {
                val took = (System.nanoTime() - started) / 1_000_000
                log.debug(
                    "choices read ${it.read.entries.joinToString { (k, n) ->
                        "$n $k"
                    }} in $took ms, merged ${it.merged}",
                )
            }
            if (ran?.keysDue == true) shared.work.ask(StageId.Keys)
            // Stopped, or for the Keys stage: it didn't finish.
            val stopped = ran?.stopped == true || ran?.keysDue == true
            val on = shared.joined.membership() != null
            shared.state.status.update {
                when {
                    // Stopped: it didn't finish, so when it last did stays as it was.
                    stopped -> it.copy(on = on)

                    ran == null || ran.stop != null -> it.copy(on = on, problem = problem)

                    else -> SyncStatus(on, lastSynced = shared.clock.instant(), problem, keyReplaced = it.keyReplaced)
                }
            }
            shared.state.save()
            shared.state.show()
            // Only a full run that met no problem: the collections are all here then. What
            // the backup holds for this device is on its way from then (the fetch stages).
            if (ran != null && !stopped && problem == null) {
                if (shared.state.reached(joining.key.libraryId, Milestone.CollectionsReady)) {
                    shared.store.await(joining.key.libraryId, listOf(Milestone.ContentsRestored))
                }
                // Fetch may have nothing left to do once the last walk ends: settled here then.
                shared.state.restored(joining.key.libraryId, shared.engines.contentSync(joining), fetched = false)
            }
            when {
                // Cancelled by the user: the next run goes on from there. Or set aside
                // for the Keys stage, which asks for it again, so it doesn't spin while
                // the Keys stage can't run.
                stopped && (shared.lock.cancelled(run) || ran?.keysDue == true) -> {
                    Pipeline.Slice.Done
                }

                stopped -> {
                    Pipeline.Slice.More
                }

                else -> {
                    // This ask is answered once Drive was read; one made since stays, and
                    // one Drive couldn't answer stays for the pipeline's retry ([freshen]).
                    if (ran != null) {
                        shared.requests.update { if (it.choicesAt == asked) it.copy(choicesAt = null) else it }
                    }
                    sliceOf(problem)
                }
            }
        }

    /**
     * While writes are stopped no sync finishes, so [EVERY] counts from the last Keys run: Drive is
     * asked again every few hours, not at every step.
     */
    private fun due(): Boolean {
        val now = shared.clock.instant()
        val asked = shared.requests.get().choicesAt
        val last = (if (shared.store.writesStopped) keysStage.ranAt else null) ?: shared.state.status.value.lastSynced
        return (asked != null && !asked.isAfter(now)) || last == null || Duration.between(last, now) >= EVERY
    }

    override fun covered(): Set<String> {
        if (shared.store.stream().isEmpty()) return emptySet()
        val joining = shared.joined.membership() ?: return emptySet()
        return shared.engines.contentSync(joining).covered()
    }

    /**
     * Upload calls it too, before it packs. The choices are read here, not asked of the Sync lane, which a
     * background run may have finished already. A read Drive couldn't answer counts, as its ask stays.
     */
    override suspend fun freshen() {
        if (shared.joined.membership() == null || shared.store.stream().isEmpty() || shared.store.writesStopped) return
        val now = shared.clock.instant()
        if (PackView.fresh(shared.state.status.value.lastSynced, shared.requests.get().choicesAt, now)) return
        shared.requests.update { it.copy(choicesAt = now) }
        slice { true }
    }
}

/**
 * One stage per kind, so each follows its own mobile-data switch; never waits for the charger.
 * Counting work ([Pipeline.Stage.pending]) never settles [Milestone.ContentsRestored].
 */
internal class FetchStage(
    private val shared: SyncShared,
    override val id: StageId,
    private val kinds: Set<ItemKind>,
    private val previewsSince: () -> Long,
) : Pipeline.Stage {
    override suspend fun pending(): Pipeline.Pending? {
        if (shared.store.stream().isEmpty() || shared.store.writesStopped) return null
        val joining = shared.joined.membership() ?: return null
        val contents = shared.engines.contentSync(joining)
        val wanted = contents.wanted(previewsSince(), kinds)
        return wanted.size.takeIf { it > 0 }?.let { Pipeline.Pending(it) }
    }

    override suspend fun slice(keepGoing: () -> Boolean): Pipeline.Slice = slice(keepGoing, Pipeline.Progress.NONE)

    override suspend fun slice(keepGoing: () -> Boolean, progress: Pipeline.Progress): Pipeline.Slice =
        shared.transfer(keepGoing) { library, contents, keepCopying ->
            // Counted by what is wanted: a preview merged into kept content restores no content.
            val wanted = contents.wanted(previewsSince()).size
            contents.fetch(previewsSince(), kinds = kinds, keepGoing = keepCopying, onDone = progress::done).also {
                shared.state.restored(library, contents, fetched = wanted > 0)
                // Details kept make previews fetchable: first, before Previews downloads their originals.
                if (id == StageId.FetchDetails && it.received > 0) shared.work.ask(StageId.FetchPreviews)
            }
        }
}

internal class UploadStage(
    private val shared: SyncShared,
    private val others: OtherDevices,
    private val syncBackup: Preference<BackupLevel>,
) : Pipeline.Stage {
    override val id = StageId.Upload

    override suspend fun pending(): Pipeline.Pending? {
        val level = syncBackup.value
        if (level == BackupLevel.Data || shared.store.stream().isEmpty() || shared.store.writesStopped) return null
        val joining = shared.joined.membership() ?: return null
        return shared.engines
            .contentSync(joining)
            .toUpload(level)
            .takeIf { it > 0 }
            ?.let { Pipeline.Pending(it) }
    }

    override suspend fun slice(keepGoing: () -> Boolean): Pipeline.Slice = slice(keepGoing, Pipeline.Progress.NONE)

    override suspend fun slice(keepGoing: () -> Boolean, progress: Pipeline.Progress): Pipeline.Slice {
        // Packing by an old view may send what another device just sent.
        others.freshen()
        return shared.transfer(keepGoing) { library, contents, keepCopying ->
            val level = syncBackup.value
            if (level == BackupLevel.Data) {
                ContentSync.Report()
            } else {
                contents.upload(level, keepCopying, onDone = progress::done).also {
                    if (it.sent > 0 && !it.stopped && contents.toUpload(level) == 0) {
                        shared.state.reached(library, Milestone.BackedUp)
                    }
                }
            }
        }
    }
}

/**
 * The commit point of what sync did. In its own lane, apart from Upload: packs sent after a copy
 * are listed by the next one, a day later at most.
 */
internal class CopyStage(
    private val shared: SyncShared,
    private val keysStage: KeysStage,
    private val syncBackup: Preference<BackupLevel>,
) : Pipeline.Stage {
    override val id = StageId.Copy

    override suspend fun pending(): Pipeline.Pending? {
        if (shared.store.stream().isEmpty() || shared.store.writesStopped) return null
        val joining = shared.joined.membership() ?: return null
        val due = shared.engines.copySync(joining, keysStage.roster(joining)).due()
        return Pipeline.Pending(null).takeIf { due || shared.store.journaled().isNotEmpty() }
    }

    override suspend fun slice(keepGoing: () -> Boolean): Pipeline.Slice =
        shared.lock.soon {
            val joining = shared.joined.membership() ?: return@soon Pipeline.Slice.Done
            val problem =
                reaching({
                    val copies = shared.engines.copySync(joining, keysStage.roster(joining))
                    copies.finishDeletes()
                    if (!copies.due()) return@soon Pipeline.Slice.Done
                    when (copies.commit(syncBackup.value)) {
                        is CopySync.Outcome.Committed -> {
                            null
                        }

                        CopySync.Outcome.BudgetSpent -> {
                            return@soon Pipeline.Slice.Waiting(Wait.DailyLimit(shared.engines.budget.resetsAt()))
                        }

                        CopySync.Outcome.Damaged -> {
                            SyncProblem.Damaged(1)
                        }

                        CopySync.Outcome.Stopped -> {
                            shared.store.stop
                        }
                    }
                }) { it }
            shared.state.status.update { it.copy(problem = shared.store.stop ?: problem ?: it.problem) }
            shared.state.show()
            sliceOf(problem)
        }
}

/** Other devices' changes arrive within this. */
private val EVERY: Duration = Duration.ofHours(6)

/** Drive out of reach or full, as a [SyncProblem]; any other exception is a bug and propagates. */
private inline fun <T> reaching(block: () -> T, failed: (SyncProblem) -> T): T =
    try {
        block()
    } catch (e: SourceException) {
        failed(SyncProblem.Unreachable(e.error))
    } catch (_: DriveFull) {
        failed(SyncProblem.DriveFull)
    }

private fun sliceOf(problem: SyncProblem?): Pipeline.Slice =
    when (problem) {
        null -> Pipeline.Slice.Done
        is SyncProblem.Unreachable -> Pipeline.Slice.Problem(problem.passes, "sync: ${problem.error.name}")
        else -> Pipeline.Slice.Problem(passes = false, "sync: ${problem::class.simpleName}")
    }

private fun problemOf(otherKey: Int, damaged: Int): SyncProblem? =
    when {
        otherKey > 0 -> SyncProblem.KeyChanged
        damaged > 0 -> SyncProblem.Damaged(damaged)
        else -> null
    }
