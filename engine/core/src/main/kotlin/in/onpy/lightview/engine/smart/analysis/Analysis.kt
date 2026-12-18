// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.analysis

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import `in`.onpy.lightview.engine.catalog.db.AnalysisCountsByPass
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.db.DueForPass
import `in`.onpy.lightview.engine.common.Logger
import `in`.onpy.lightview.engine.data.kept.PreviewFiles
import `in`.onpy.lightview.engine.models.AnalysisKind
import `in`.onpy.lightview.engine.models.Component
import `in`.onpy.lightview.engine.models.Model
import `in`.onpy.lightview.engine.models.ModelCatalog
import `in`.onpy.lightview.engine.models.ModelPack
import `in`.onpy.lightview.engine.models.ModelRuntime
import `in`.onpy.lightview.engine.models.Models
import `in`.onpy.lightview.engine.models.PhoneOriginals
import `in`.onpy.lightview.engine.models.PixelDecoder
import `in`.onpy.lightview.engine.models.map
import `in`.onpy.lightview.engine.smart.derived.DerivedStore
import `in`.onpy.lightview.engine.work.Activity
import `in`.onpy.lightview.engine.work.Pipeline
import `in`.onpy.lightview.engine.work.StageId
import `in`.onpy.lightview.engine.work.Wait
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
 * - The lowest-ranked pass with photos due runs first, so a new photo's first pass comes before any old
 *   photo's deeper one.
 * - A pass's models stay open between slices, as opening costs about half a second in a background job.
 * - Each photo's attempt is counted before its models run, so a photo that keeps killing the process is
 *   set aside. A photo a model refuses is recorded as failed, not retried.
 * - A model that won't load holds back only its pass, for this process.
 * - Low memory or heat ends a slice and the stage rests for [REST], doubled each time it is found again
 *   before a batch is kept, up to [REST_MOST], so it doesn't spin; so does Photo search's text tower
 *   taking the memory from the image pass ([Towers]).
 * - A mode change ends a slice before its next photo, and its batch is not kept.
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
    private val log: Logger = Logger.None,
    private val batch: Int = BATCH,
    private val mode: () -> PeopleMode,
    private val work: CoroutineContext = EmptyCoroutineContext,
    private val towers: Towers = Towers(),
    private val originals: PhoneOriginals = PhoneOriginals.NONE,
) : Pipeline.Stage {
    override val id = StageId.Analysis

    private class Target(val pass: Pass, val files: Map<Model, File>, val installs: List<Long>)

    /** With the installs that failed: retried by the next process, or after any of them is downloaded again. */
    private val heldBack = ConcurrentHashMap<PassId, List<Long>>()

    private class Rest(val why: Wait, val until: Instant, val times: Int)

    @Volatile
    private var rest: Rest? = null

    private class Kept(val target: Target, val ports: PassPorts) {
        fun fits(other: Target) = target.files == other.files && target.installs == other.installs
    }

    /** Taken by a slice while it runs, so [release] closes only ports no slice uses. */
    private val idle = AtomicReference<Kept?>()

    @Volatile
    private var released = false

    private enum class Batch { Kept, Held, Stopped, Strained, Empty }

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
            switchSets()
            return null
        }
        val counts = counts()
        val photos = AnalysisKind.entries.sumOf { progress(counts, it).left }
        if (photos > 0) return Pipeline.Pending(photos)
        switchSets()
        return null
    }

    fun counts(): Map<PassId, PassCount> = byPass(catalog.analysisQueries.analysisCountsByPass().executeAsList())

    /** [counts]' photos left, for one pass only. */
    fun left(pass: PassId): Int =
        catalog.analysisQueries
            .analysisLeft(pass.value)
            .executeAsOne()
            .toInt()

    /** Paced: the query reads every photo's due passes and attempts, so run on every change it kept a core busy. */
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
            .map(::byPass)
            .distinctUntilChanged()

    private fun byPass(rows: List<AnalysisCountsByPass>): Map<PassId, PassCount> =
        rows.associate { passOf(it.pass) to PassCount(it.left_count.toInt(), it.done_count.toInt()) }

    override suspend fun later(): Instant? {
        val backoff =
            catalog.analysisQueries
                .analysisNextAttempt(clock.millis())
                .executeAsOneOrNull()
                ?.next_at
                ?.let(Instant::ofEpochMilli)
        val until = restNow()?.until ?: return backoff
        return if (backoff == null || backoff.isBefore(until)) until else backoff
    }

    private fun restNow() = rest?.takeIf { it.until.isAfter(clock.instant()) }

    override fun resting(): Wait? = restNow()?.why

    override suspend fun slice(keepGoing: () -> Boolean): Pipeline.Slice = withContext(work) { sliceNow(keepGoing) }

    private fun sliceNow(keepGoing: () -> Boolean): Pipeline.Slice {
        restNow()?.let { return Pipeline.Slice.Waiting(it.why) }
        val started = mode()
        val targets = recordTargets().toMutableMap()
        switchSets()
        released = false
        var kept = idle.getAndSet(null)
        var stopped = false
        try {
            while (true) {
                val pass = lowestDue() ?: return settled()
                val target = targets[pass] ?: return settled()
                val reused = kept?.takeIf { it.fits(target) }
                val open =
                    reused ?: Kept(target, PassPorts(runtime, target.files, towers)).also {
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
                                    rest = null
                                    lowestDue() == pass
                                }
                            }
                    }
                    switchSets()
                } finally {
                    log.debug(report.line(open.ports))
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
        switchSets()
        savedNow.update { it.copy(settled = true) }
        return Pipeline.Slice.Done
    }

    private fun switchSets() {
        switchComparer()
        plans.components
            .flatMap { plans.plan(it, mode()).passes }
            .filterIsInstance<Pass.Encode>()
            .forEach { store.switchImageSet(it) }
    }

    private fun switchComparer() {
        val comparer = plans.plan(Component.People, mode()).comparer?.key ?: return
        val active = store.activeComparer() ?: return
        val first = plans.plan(Component.People, PeopleMode.Standard).comparer?.key
        val switched = store.switchComparer(comparer, fallback = first)
        val now = store.activeComparer()
        if (now != active) log.info("people: comparer ${now?.value}")
        if (switched && now == comparer && active != comparer) dropUnusedComparers()
    }

    /** A process that died between a switch and its drop left the old comparer behind. */
    @Volatile
    private var comparersDropped = false

    private fun dropUnusedComparers() {
        store.dropComparersBut(plans.components.flatMapTo(HashSet()) { plans.plan(it, mode()).comparers })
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
                            DerivedStore.Result.Failed(
                                target.pass.kind,
                                outcome.detail,
                                (target.pass as? Pass.Encode)?.set,
                            )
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

                // Last, so a lease is taken only when the photo will run.
                pass is Pass.Encode && !ports.mayEncode() -> Wait.Memory

                else -> return null
            }
        val times = (rest?.times ?: 0) + 1
        val length = REST.multipliedBy(1L shl (times - 1).coerceAtMost(REST_DOUBLINGS))
        rest = Rest(why, clock.instant().plus(minOf(length, REST_MOST)), times)
        return why
    }

    private fun analyse(pass: Pass, contentKey: String, ports: PassPorts, report: PassReport): PassResult {
        val side = PassRunner.decodeSide(pass)
        val master = files.master(contentKey)
        val pixels =
            report.time(Step.Decode) {
                if (master.isFile) {
                    decoder.decode(master, side)
                } else {
                    catalog.previewQueries
                        .phoneLocatorOf(contentKey)
                        .executeAsOneOrNull()
                        ?.let { originals.decode(it, side) }
                }
            } ?: return PassResult.PhotoFailed(UNDECODABLE)
        return PassRunner.run(pass, ports, pixels, report) { store.points(contentKey) }
    }

    /** A pass whose derivation changed starts afresh: attempts a crash left under the old one say nothing. */
    private fun recordTargets(): Map<PassId, Target> =
        // Under the store's lock: a component removed meanwhile can't get its target back.
        store.locked { recordTargetsNow() }

    private fun recordTargetsNow(): Map<PassId, Target> {
        val targets =
            plans.components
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

        /** Bump when our image-vector pre-processing changes: photos are encoded again into a new [ImageSet]. */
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

        val REST: Duration = Duration.ofMinutes(1)

        val REST_MOST: Duration = Duration.ofMinutes(15)

        private const val REST_DOUBLINGS = 4

        const val BATCH = 32

        private const val UNDECODABLE = "the preview couldn't be decoded"
    }
}

data class PassCount(val left: Int, val done: Int) {
    val total get() = left + done
}

data class Progress(val left: Int, val total: Int, val firstPassDone: Boolean)
