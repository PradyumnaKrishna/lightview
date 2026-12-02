// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.db.DueForPass
import `in`.onpy.lightview.engine.pipeline.Pipeline
import `in`.onpy.lightview.engine.pipeline.StageId
import `in`.onpy.lightview.engine.pipeline.Wait
import `in`.onpy.lightview.engine.preview.PreviewFiles
import `in`.onpy.lightview.engine.work.Activity
import `in`.onpy.lightview.engine.work.Placement
import `in`.onpy.lightview.engine.work.WorkAttempts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/**
 * Runs each component's [Plan] over kept masters only, never downloading: a photo is due for a pass when
 * its result is missing or came from another [Pass.derivation], so a bump re-derives offline.
 *
 * - **Reads kept masters only:** it never downloads. A photo is due
 *   for a pass when its master is kept and its result for the pass is missing or was derived
 *   from anything but the current [Pass.derivation]: other model files or another
 *   pre-processing version. A bump therefore re-derives from kept masters with no Drive reads.
 *   What is due follows `analysis_due` (a deeper find pass runs only where the pass before it
 *   gated the photo in, and covers that pass; a compare pass runs where the deepest find found
 *   faces, after every find, and embeds the faces it kept again).
 * - **Targets** are the passes whose models are all installed and which the [runtime] runs,
 *   less any held back in this process; they are written to the catalog before work, as
 *   other stages record theirs, and only when they changed.
 * - **Pass by pass:** a slice runs the lowest-ranked pass with photos due, newest first, and
 *   looks again after each batch, so a new photo's first pass comes before any old photo's
 *   deeper one. It opens only that pass's models and closes them before another pass.
 *   A slice stopped with work left ([Pipeline.Slice.More]) keeps them open for the next, as
 *   opening costs about half a second in a background job, until another pass needs others,
 *   the pipeline moves on to another stage or ends the run ([movedOn]), or memory is short
 *   ([release]). A session's threads are set at its open from where the process runs, so ports
 *   opened in front are reopened once it runs in the background, and the other way round.
 * - **Batches** of [batch] photos kept in one transaction each: a stop loses at most the
 *   batch in hand, which is due again for that pass only.
 * - **Outcomes, not retries, for photos:** a master that won't decode, or that a model
 *   refuses or answers with nonsense (non-finite values, a vector per face missing), is
 *   recorded as failed for that derivation and not tried again until it changes.
 *   **Attempts are for crashes:** each photo's attempt is counted before its models run, so
 *   a photo that keeps killing the process is set aside after [WorkAttempts.maxAttempts].
 * - **A model that won't load or run** holds back that pass for this process, and [unloadable]
 *   hears its pack (which marks it broken when its files are damaged); the other passes go
 *   on, so a deeper finder's trouble leaves the first pass and People as they were.
 * - **The comparer switch:** while People groups with another comparer than the mode's, the
 *   stage asks the store to switch ([DerivedStore.switchComparer]) whenever it finds no work, at
 *   the start of each slice and after each pass a slice ran; the store allows it once no pass of
 *   faces has a photo open. A comparer neither active nor run by the mode's plans is dropped
 *   after a switch, when the targets change (a mode left before its switch) and once per process.
 *   A slice runs the mode it started under: a mode changed meanwhile ends it before its next
 *   photo, and what its batch found is not kept.
 *
 * **Memory and heat:** before each photo the stage reads the [phone] once. When memory is low, or
 * its headroom is under what the pass's sessions not open yet need ([Model.sessionBytes]) plus
 * [MEMORY_MARGIN] (open ones are already out of it), or the phone [PhoneLoad.holds] one of those
 * models, or the phone is hot, it closes its ports and
 * ends the slice as [Pipeline.Slice.Waiting] for [Wait.Memory] or [Wait.Hot]; it then rests for
 * [REST] (a slice started meanwhile ends the same way, and [later] says when to come back), so a
 * stage that keeps failing the check doesn't spin.
 *
 * Hidden photos are analysed like any other: hiding them from people and search is the
 * queries' job.
 *
 * @param plans what each component runs.
 * @param mode People's committed mode, read whenever the targets are.
 * @param unloadable hears a pack whose model won't load or run, with why
 *   ([SmartFeatures.unloadable]).
 * @param phone its memory and heat, read before each photo.
 * @param timing told one [PassReport] line for each pass a slice ran, for the log.
 * @param placement where the process runs now, read as a slice takes up the ports kept open.
 */
class Analysis(
    private val catalog: CatalogDatabase,
    private val store: DerivedStore,
    private val plans: ModelCatalog,
    private val models: Models,
    private val runtime: ModelRuntime,
    private val decoder: PixelDecoder,
    private val files: PreviewFiles,
    private val attempts: WorkAttempts,
    private val activity: Activity,
    private val clock: Clock,
    private val unloadable: (ModelPack, String) -> Unit,
    private val phone: PhoneLoad = PhoneLoad.Idle,
    private val timing: (String) -> Unit = {},
    private val batch: Int = BATCH,
    private val placement: () -> Placement = Placement::current,
    private val mode: () -> PeopleMode,
    private val work: CoroutineContext = EmptyCoroutineContext,
) : Pipeline.Stage {
    override val id = StageId.Analysis

    /** A pass to run: the installed file of each of its models, and when they were installed. */
    private class Target(val pass: Pass, val files: Map<Model, File>, val installs: List<Long>)

    /** With the installs that failed: retried by the next process, or after any of them is downloaded again. */
    private val heldBack = ConcurrentHashMap<PassId, List<Long>>()

    /** A rest after a stop for memory or heat: why, and until when. */
    private class Rest(val why: Wait, val until: Instant)

    @Volatile
    private var rest: Rest? = null

    private class Kept(
        val files: Map<Model, File>,
        val installs: List<Long>,
        val placement: Placement,
        val ports: PassPorts,
    ) {
        fun fits(target: Target, now: Placement) =
            files == target.files &&
                installs == target.installs &&
                placement.inFront == now.inFront &&
                placement.cores == now.cores
    }

    /** Taken by a slice while it runs, so [release] closes only ports no slice uses. */
    private val idle = AtomicReference<Kept?>()

    @Volatile
    private var released = false

    /** How a batch of one pass ended. */
    private enum class Batch { Kept, Held, Stopped, Strained, Empty }

    /** What this process's slices have kept: [batches] so far, and whether the last slice found nothing left. */
    data class Saved(val batches: Long, val settled: Boolean)

    private val savedNow = MutableStateFlow(Saved(0, settled = false))

    /** Cheap to follow batch by batch, where [countChanges] runs a query over every photo. */
    val saved: StateFlow<Saved> = savedNow.asStateFlow()

    /**
     * Counts photos waiting out a backoff only while one is due now: with every photo waiting a run could
     * do nothing, and [later] brings the stage back.
     */
    override suspend fun pending(): Pipeline.Pending? {
        if (recordTargets().isEmpty()) return null
        if (!catalog.analysisQueries.anyDueForAnalysis(clock.millis()).executeAsOne()) {
            switchComparer()
            return null
        }
        val left = left()
        val photos =
            AnalysisKind.entries.sumOf { kind ->
                val passes = PassId.entries.filter { it.kind == kind }
                left[passes.first()]?.takeIf { it > 0 } ?: passes.drop(1).sumOf { left[it] ?: 0 }
            }
        if (photos > 0) return Pipeline.Pending(photos)
        switchComparer()
        return null
    }

    /** What is left of each pass that has any, waiting out a backoff included. */
    fun left(): Map<PassId, Int> =
        catalog.analysisQueries
            .analysisLeftByPass()
            .executeAsList()
            .associate { row -> passOf(row.pass) to row.count.toInt() }

    /** What each target pass has left and has done, from one query. */
    fun counts(): Map<PassId, PassCount> =
        catalog.analysisQueries
            .analysisCountsByPass()
            .executeAsList()
            .associate { passOf(it.pass) to PassCount(it.left_count.toInt(), it.done_count.toInt()) }

    /**
     * [counts] now, then again after changes that could alter it, at most once per [every],
     * ending on the latest: for screens. The query reads every photo's due passes; run after each
     * write, as analysis saves photo by photo, it kept a core busy. Work that only follows
     * analysis follows [saved].
     */
    fun countChanges(every: Duration = COUNTS_EVERY): Flow<Map<PassId, PassCount>> =
        catalog.analysisQueries
            .analysisCountsByPass()
            .asFlow()
            // Paced before the query runs, so changes meanwhile cost one run, not one each.
            .conflate()
            .transform {
                emit(it)
                delay(every.toMillis())
            }.mapToList(Dispatchers.IO)
            .map { rows ->
                rows.associate { passOf(it.pass) to PassCount(it.left_count.toInt(), it.done_count.toInt()) }
            }.distinctUntilChanged()

    override suspend fun later(): Instant? {
        val backoff =
            catalog.analysisQueries
                .analysisNextAttempt(clock.millis())
                .executeAsOneOrNull()
                ?.next_at
                ?.let(Instant::ofEpochMilli)
        val until = resting()?.until ?: return backoff
        return if (backoff == null || backoff.isBefore(until)) until else backoff
    }

    private fun resting() = rest?.takeIf { it.until.isAfter(clock.instant()) }

    override suspend fun slice(keepGoing: () -> Boolean): Pipeline.Slice = withContext(work) { sliceNow(keepGoing) }

    private fun sliceNow(keepGoing: () -> Boolean): Pipeline.Slice {
        resting()?.let { return Pipeline.Slice.Waiting(it.why) }
        val started = mode()
        val targets = recordTargets().toMutableMap()
        switchComparer()
        released = false
        var kept = idle.getAndSet(null)
        var stopped = false
        try {
            while (true) {
                val pass = lowestDue() ?: return settled()
                val target = targets[pass] ?: return settled()
                val now = placement()
                val reused = kept?.takeIf { it.fits(target, now) }
                val open =
                    reused ?: Kept(target.files, target.installs, now, PassPorts(runtime, target.files)).also {
                        kept?.ports?.close()
                        kept = it
                    }
                val report = PassReport(target.pass, reused = reused != null)
                try {
                    var again = true
                    while (again) {
                        val due =
                            catalog.analysisQueries
                                .dueForPass(pass.value, clock.millis(), batch.toLong())
                                .executeAsList()
                        again =
                            when (batch(target, open.ports, due, started, keepGoing, report)) {
                                Batch.Stopped -> {
                                    stopped = true
                                    return Pipeline.Slice.More
                                }

                                Batch.Strained -> {
                                    return Pipeline.Slice.Waiting(checkNotNull(rest).why)
                                }

                                // The store kept nothing of the batch (a component removed, a preview replaced):
                                // the same photos would be due again, so the slice ends.
                                Batch.Empty -> {
                                    return settled()
                                }

                                Batch.Held -> {
                                    false.also { targets -= pass }
                                }

                                Batch.Kept -> {
                                    lowestDue() == pass
                                }
                            }
                    }
                    switchComparer()
                } finally {
                    timing(report.line(open.ports))
                }
            }
        } finally {
            if (stopped) idle.set(kept) else kept?.ports?.close()
            // After the set: a release that missed the ports set the flag before taking them.
            if (released) idle.getAndSet(null)?.ports?.close()
        }
    }

    override fun movedOn() {
        idle.getAndSet(null)?.ports?.close()
    }

    /** Closing may delete marker files, so call it off the main thread. */
    fun release() {
        released = true
        movedOn()
    }

    private fun settled(): Pipeline.Slice {
        switchComparer()
        savedNow.update { it.copy(settled = true) }
        return Pipeline.Slice.Done
    }

    private fun switchComparer() {
        val comparer = plans.plan(Component.People, mode()).comparer?.key ?: return
        val active = store.activeComparer() ?: return
        val first = plans.plan(Component.People, PeopleMode.Standard).comparer?.key
        val switched = store.switchComparer(comparer, fallback = first) == DerivedStore.Switch.Done
        val now = store.activeComparer()
        if (now != active) timing("people comparer ${now?.value}")
        if (switched && now == comparer && active != comparer) dropUnusedComparers()
    }

    /** A process that died between a switch and its drop left the old comparer behind. */
    @Volatile
    private var comparersDropped = false

    /** Drops every comparer but the active one and those the mode's plans run. */
    private fun dropUnusedComparers() {
        val kept =
            Component.entries
                .flatMap { plans.plan(it, mode()).passes }
                .flatMap { it.models }
                .filter { it.role == Role.FaceEmbedder }
                .mapTo(HashSet()) { it.key }
        store.dropComparersBut(kept)
        comparersDropped = true
    }

    private fun lowestDue(): PassId? =
        catalog.analysisQueries
            .lowestDuePass(clock.millis())
            .executeAsOneOrNull()
            ?.let(::passOf)

    private fun passOf(value: String) = PassId.entries.first { it.value == value }

    private fun batch(
        target: Target,
        ports: PassPorts,
        due: List<DueForPass>,
        started: PeopleMode,
        keepGoing: () -> Boolean,
        report: PassReport,
    ): Batch {
        if (due.isEmpty()) return Batch.Empty
        val records = mutableListOf<DerivedStore.Record>()
        var kept = 0
        var gone = 0
        var work: Activity.Work? = null
        try {
            for (item in due) {
                if (!keepGoing() || mode() != started) {
                    report.stop = PassReport.Stop.KeepGoing
                    return Batch.Stopped
                }
                strain(target.pass, ports)?.let { why ->
                    report.stop = if (why == Wait.Memory) PassReport.Stop.Memory else PassReport.Stop.Heat
                    return Batch.Strained
                }
                // One row per content, grouped from files that all have both.
                val assetId = checkNotNull(item.asset_id)
                if (!attempts.begin(WorkAttempts.Stage.Analysis, item.content_key, assetId)) {
                    gone++
                    continue
                }
                work = activity.start(Activity.Stage.Analysis, assetId, item.name.orEmpty())
                val result =
                    when (val outcome = analyse(target.pass, item.content_key, ports, report)) {
                        is PassResult.Kept -> {
                            report.done++
                            outcome.result
                        }

                        is PassResult.PhotoFailed -> {
                            report.failed++
                            DerivedStore.Result.Failed(target.pass.kind, outcome.detail)
                        }

                        is PassResult.Unloadable -> {
                            holdBack(target, outcome)
                            attempts.finish(WorkAttempts.Stage.Analysis, item.content_key, assetId)
                            report.stop = PassReport.Stop.Unloadable
                            return Batch.Held
                        }
                    }
                records += DerivedStore.Record(item.content_key, target.pass.id, target.pass.derivation, result)
                // The models are done with it: its attempt is closed now, not with the batch,
                // so a crash on a later photo counts against that photo alone. Results not
                // kept yet are only due again.
                attempts.finish(WorkAttempts.Stage.Analysis, item.content_key, assetId)
                work.finish(
                    if (result is DerivedStore.Result.Failed) Activity.Outcome.Failed else Activity.Outcome.Done,
                )
            }
        } finally {
            // Stopped part-way by a failure of the code's own: the photo stays counted.
            work?.finish(Activity.Outcome.Stopped)
            // Under the lock a mode change drops comparers under: one committed before it keeps none
            // of what the old mode's comparer gave, one after it drops what was kept.
            kept = store.locked { if (mode() == started) store.record(records) else 0 }
            report.kept += kept
            if (kept > 0) savedNow.update { Saved(it.batches + 1, settled = false) }
        }
        // Removed assets are no longer due, so the next batch holds the rest.
        if (kept > 0 || gone == due.size) return Batch.Kept
        report.stop = PassReport.Stop.NothingKept
        return Batch.Empty
    }

    private fun strain(pass: Pass, ports: PassPorts): Wait? {
        val memory = phone.memory()
        val unopened = ports.unopened(pass)
        val why =
            when {
                memory.low ||
                    memory.headroomBytes < unopened.sumOf { it.sessionBytes } + MEMORY_MARGIN ||
                    unopened.any(phone::holds) -> Wait.Memory

                phone.hot() -> Wait.Hot

                else -> return null
            }
        rest = Rest(why, clock.instant().plus(REST))
        return why
    }

    /** Runs [pass] on [contentKey]'s master with the ports a pass holds open. */
    private fun analyse(pass: Pass, contentKey: String, ports: PassPorts, report: PassReport): PassResult {
        val pixels =
            report.time(Step.Decode) { decoder.decode(files.master(contentKey), PassRunner.decodeSide(pass)) }
                ?: return PassResult.PhotoFailed(UNDECODABLE)
        return PassRunner.run(pass, ports, pixels, report) { store.points(contentKey) }
    }

    /** A pass whose derivation changed starts afresh: attempts a crash left under the old one say nothing. */
    private fun recordTargets(): Map<PassId, Target> =
        // Under the store's lock: a component removed meanwhile can't get its target back.
        store.locked { recordTargetsNow() }

    private fun recordTargetsNow(): Map<PassId, Target> {
        val targets =
            Component.entries
                .flatMap { plans.plan(it, mode()).passes }
                .mapNotNull(::target)
                .associateBy { it.pass.id }
        val wanted = targets.mapValues { it.value.row() }
        val held =
            catalog.analysisQueries
                .analysisTargets()
                .executeAsList()
                .associate { it.pass to TargetRow(it.kind, it.derivation, it.rank, it.after, it.gate) }
        val changed = wanted.mapKeys { it.key.value } != held
        if (changed) {
            catalog.transaction {
                PassId.entries.forEach { id ->
                    val row = wanted[id]
                    if (row == null) {
                        catalog.analysisQueries.dropAnalysisTarget(id.value)
                    } else {
                        catalog.analysisQueries.setAnalysisTarget(
                            id.value,
                            row.kind,
                            row.derivation,
                            row.rank,
                            row.after,
                            row.gate,
                        )
                    }
                }
                if (wanted.any { (id, row) -> held[id.value]?.derivation.let { it != null && it != row.derivation } }) {
                    catalog.analysisQueries.dropAnalysisAttempts()
                }
            }
        }
        if (changed || !comparersDropped) dropUnusedComparers()
        return targets
    }

    private fun target(pass: Pass): Target? {
        val states =
            pass.models
                .map { plans.packOf(it) }
                .distinct()
                .map { models.state(it) }
        val installed = states.filterIsInstance<Models.State.On>()
        if (installed.size != states.size || !runtime.roles.containsAll(pass.models.map { it.role })) return null
        val installs = installed.map { it.installedAt }
        if (heldBack[pass.id] == installs) return null
        val files =
            pass.models.associateWith { model ->
                installed.single { it.pack == plans.packOf(model) }.files.getValue(model.role)
            }
        return Target(pass, files, installs)
    }

    private data class TargetRow(
        val kind: String,
        val derivation: String,
        val rank: Long,
        val after: String?,
        val gate: Double?,
    )

    private fun Target.row(): TargetRow {
        val select = pass.select
        val after =
            when (select) {
                Select.Every -> null
                is Select.Gated -> select.after
                Select.WithFaces -> PassId.entries.first { it.kind == pass.kind }
            }
        return TargetRow(
            pass.kind.dbValue,
            pass.derivation,
            pass.rank.toLong(),
            after?.value,
            (select as? Select.Gated)?.gate?.toDouble(),
        )
    }

    private fun holdBack(target: Target, outcome: PassResult.Unloadable) {
        heldBack[target.pass.id] = target.installs
        catalog.analysisQueries.dropAnalysisTarget(target.pass.id.value)
        unloadable(plans.packOf(outcome.model), outcome.detail)
    }

    companion object {
        /** Bump when our face pre-processing (decoding, cropping, alignment, what is kept) changes. */
        const val FACES_VERSION = 3L

        /** Bump when our image-vector pre-processing changes. */
        const val IMAGE_VERSION = 1L

        const val MEMORY_MARGIN = 64L shl 20

        /** A batch moves a large library's bar only a fraction of a percent. */
        val COUNTS_EVERY: Duration = Duration.ofSeconds(5)

        /**
         * The first pass alone while it has photos left, so photos moving on to a deeper pass don't lower
         * it; then the deeper passes together.
         */
        fun progress(counts: Map<PassId, PassCount>, kind: AnalysisKind): Progress {
            val first = PassId.entries.first { it.kind == kind }
            counts[first]?.takeIf { it.left > 0 }?.let { return Progress(it.left, it.total, firstPassDone = false) }
            val deeper = counts.filterKeys { it.kind == kind && it != first }.values
            return Progress(deeper.sumOf { it.left }, deeper.sumOf { it.total }, firstPassDone = true)
        }

        /** How long the stage rests after a stop for memory or heat. */
        val REST: Duration = Duration.ofMinutes(1)

        const val BATCH = 32

        private const val UNDECODABLE = "the preview couldn't be decoded"
    }
}

data class PassCount(val left: Int, val done: Int) {
    val total get() = left + done
}

data class Progress(val left: Int, val total: Int, val firstPassDone: Boolean)
