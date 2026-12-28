// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.analysis

import app.cash.sqldelight.coroutines.asFlow
import `in`.onpy.lightview.engine.catalog.db.AnalysisCountsByPass
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.db.DueForPass
import `in`.onpy.lightview.engine.common.Logger
import `in`.onpy.lightview.engine.data.db.phoneIdOf
import `in`.onpy.lightview.engine.library.previews.OpenedMaster
import `in`.onpy.lightview.engine.models.AnalysisKind
import `in`.onpy.lightview.engine.models.Component
import `in`.onpy.lightview.engine.models.Model
import `in`.onpy.lightview.engine.models.ModelPack
import `in`.onpy.lightview.engine.models.ModelRuntime
import `in`.onpy.lightview.engine.models.Models
import `in`.onpy.lightview.engine.models.PhoneOriginals
import `in`.onpy.lightview.engine.models.PixelDecoder
import `in`.onpy.lightview.engine.models.Pixels
import `in`.onpy.lightview.engine.models.Role
import `in`.onpy.lightview.engine.smart.derived.DerivedStore
import `in`.onpy.lightview.engine.work.Activity
import `in`.onpy.lightview.engine.work.Pipeline
import `in`.onpy.lightview.engine.work.StageId
import `in`.onpy.lightview.engine.work.Wait
import `in`.onpy.lightview.engine.work.WorkAttempts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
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
import java.util.concurrent.Executors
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
 */
class Analysis internal constructor(
    private val catalog: CatalogDatabase,
    private val store: DerivedStore,
    private val plans: AnalysisPlans,
    private val models: Models,
    private val runtime: ModelRuntime,
    private val pixels: PhotoPixels,
    private val attempts: WorkAttempts,
    private val activity: Activity,
    private val clock: Clock,
    private val unloadable: (ModelPack, String) -> Unit,
    private val phone: PhoneLoad = PhoneLoad.Idle,
    private val log: Logger = Logger.None,
    private val batch: Int = BATCH,
    private val work: CoroutineContext = EmptyCoroutineContext,
    private val towers: Towers = Towers(),
) : Pipeline.Stage {
    override val id = StageId.Analysis

    internal val counts = AnalysisCounts(catalog) { pixels.phoneReadable }

    private val duePhotos = DuePhotos(catalog, clock) { pixels.phoneReadable }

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

    internal data class Saved(val batches: Long, val settled: Boolean)

    private val savedNow = MutableStateFlow(Saved(0, settled = false))

    /** Cheap to follow batch by batch, where [AnalysisCounts.changes] runs a query over every photo. */
    internal val saved: StateFlow<Saved> = savedNow.asStateFlow()

    /**
     * Counts photos waiting out a backoff only while one is due now: with every photo waiting a run could
     * do nothing, and [later] brings the stage back.
     */
    override suspend fun pending(): Pipeline.Pending? {
        if (recordTargets().isEmpty()) return null
        if (duePhotos.allWaiting()) {
            switchSets()
            return null
        }
        val counts = counts.now()
        val photos = AnalysisKind.entries.sumOf { progress(counts, it).left }
        if (photos > 0) return Pipeline.Pending(photos)
        switchSets()
        return null
    }

    override suspend fun later(): Instant? {
        val backoff = duePhotos.nextAttempt()
        val until = restNow()?.until ?: return backoff
        return if (backoff == null || backoff.isBefore(until)) until else backoff
    }

    private fun restNow() = rest?.takeIf { it.until.isAfter(clock.instant()) }

    override fun resting(): Wait? = restNow()?.why

    override suspend fun slice(keepGoing: () -> Boolean): Pipeline.Slice = withContext(work) { sliceNow(keepGoing) }

    private fun sliceNow(keepGoing: () -> Boolean): Pipeline.Slice {
        restNow()?.let { return Pipeline.Slice.Waiting(it.why) }
        val targets = recordTargets().toMutableMap()
        switchSets()
        released = false
        var kept = idle.getAndSet(null)
        var stopped = false
        try {
            while (true) {
                val pass = duePhotos.lowestPass() ?: return settled()
                val target = targets[pass] ?: return settled()
                val reused = kept?.takeIf { it.fits(target) }
                val open =
                    reused ?: Kept(target, PassPorts(runtime, target.files, towers)).also {
                        kept?.ports?.close()
                        kept = it
                    }
                val report = PassReport(target.pass, reused = reused != null)
                // Kept for this slice at most. A photo gone or replaced since is caught as its attempt begins or
                // its result is recorded.
                val page = ArrayDeque<DueForPass>()
                try {
                    var again = true
                    while (again) {
                        if (page.isEmpty()) {
                            page += duePhotos.page(pass, atLeast = batch)
                            // Any analysed before a catalog rebuild are put back, and so are due no more.
                            val keys = page.map { it.content_key }
                            if (store.state.recall(target.pass.id, target.pass.derivation, keys) > 0) {
                                page.clear()
                                rest = null
                                again = duePhotos.lowestPass() == pass
                                continue
                            }
                        }
                        val next = List(minOf(batch, page.size)) { page.removeFirst() }
                        again =
                            when (batch(target, open.ports, next, keepGoing, report)) {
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
                                    page.isNotEmpty() || duePhotos.lowestPass() == pass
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
    internal fun release() {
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
            .flatMap { plans.plan(it).passes }
            .filterIsInstance<Pass.Encode>()
            .forEach { pass -> store.images.switch(pass) }
    }

    private fun switchComparer() {
        val model = plans.plan(Component.People).comparer ?: return
        val comparer = model.key
        val active = store.activeComparer() ?: return
        val switched = store.switchComparer(comparer)
        val now = store.activeComparer()
        if (now != active) log.info("people: comparer ${now?.value}")
        if (switched && now == comparer && active != comparer) dropUnusedComparers()
    }

    /** A process that died between a switch and its drop left the old comparer behind. */
    @Volatile
    private var comparersDropped = false

    private fun dropUnusedComparers() {
        val kept =
            plans.components
                .flatMap { plans.plan(it).models }
                .filter { it.role == Role.FaceEmbedder }
                .mapTo(HashSet()) { it.key }
        store.dropComparersBut(kept)
        comparersDropped = true
    }

    private fun batch(
        target: Target,
        ports: PassPorts,
        due: List<DueForPass>,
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
                if (!keepGoing()) {
                    report.stop = PassReport.Stop.KeepGoing
                    return Batch.Stopped
                }
                strain(target.pass, ports)?.let { why ->
                    report.stop = if (why == Wait.Memory) PassReport.Stop.Memory else PassReport.Stop.Heat
                    return Batch.Strained
                }
                // One row per content, grouped from files that all have both.
                val assetId = checkNotNull(item.asset_id)
                if (!attempts.begin(StageId.Analysis, item.content_key, assetId)) {
                    gone++
                    continue
                }
                work = activity.start(StageId.Analysis, assetId, item.name.orEmpty())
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
                            attempts.finish(StageId.Analysis, item.content_key, assetId)
                            report.stop = PassReport.Stop.Unloadable
                            return Batch.Held
                        }

                        PassResult.Missing -> {
                            // refetch takes this kept master out of analysis_due, so the next batch won't get it.
                            pixels.askAgain(item.content_key)
                            attempts.finish(StageId.Analysis, item.content_key, assetId)
                            work.finish(Activity.Outcome.Stopped)
                            gone++
                            continue
                        }

                        PassResult.Unavailable -> {
                            attempts.defer(StageId.Analysis, item.content_key)
                            work.finish(Activity.Outcome.Stopped)
                            gone++
                            continue
                        }
                    }
                records += DerivedStore.Record(item.content_key, target.pass.id, target.pass.derivation, result)
                // The models are done with it: its attempt is closed now, not with the batch,
                // so a crash on a later photo counts against that photo alone. Results not
                // kept yet are only due again.
                attempts.finish(StageId.Analysis, item.content_key, assetId)
                work.finish(
                    if (result is DerivedStore.Result.Failed) Activity.Outcome.Failed else Activity.Outcome.Done,
                )
            }
        } finally {
            // Stopped part-way by a failure of the code's own: the photo stays counted.
            work?.finish(Activity.Outcome.Stopped)
            kept = store.locked { store.record(records) }
            report.kept += kept
            if (kept > 0) savedNow.update { Saved(it.batches + 1, settled = false) }
        }
        // Removed assets and masters asked again are no longer due, so the next batch holds the rest.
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
        val decoded =
            when (val photo = report.time(Step.Decode) { pixels.decode(contentKey, side) }) {
                is PhotoPixels.Photo.Decoded -> photo.pixels
                PhotoPixels.Photo.Missing -> return PassResult.Missing
                PhotoPixels.Photo.Unavailable -> return PassResult.Unavailable
                PhotoPixels.Photo.Unreadable -> return PassResult.PhotoFailed(UNDECODABLE)
            }
        return PassRunner.run(pass, ports, decoded, report)
    }

    /** A pass whose derivation changed starts afresh: attempts a crash left under the old one say nothing. */
    private fun recordTargets(): Map<PassId, Target> =
        // Under the store's lock: a component removed meanwhile can't get its target back.
        store.locked { recordTargetsNow() }

    private fun recordTargetsNow(): Map<PassId, Target> {
        val targets =
            plans.components
                .flatMap { plans.plan(it).passes }
                .mapNotNull(::target)
                .associateBy { it.pass.id }
        val wanted = targets.mapValues { it.value.row() }
        val wantedById = wanted.mapKeys { it.key.value }
        val held =
            catalog.analysisQueries
                .analysisTargets()
                .executeAsList()
                .associate { it.pass to TargetRow(it.kind, it.derivation, it.rank) }
        val changed = wantedById != held
        if (changed) {
            catalog.transaction {
                (PassId.entries.map { it.value } + held.keys).toSet().forEach { id ->
                    val row = wantedById[id]
                    if (row == null) {
                        catalog.analysisQueries.dropAnalysisTarget(id)
                    } else {
                        catalog.analysisQueries.setAnalysisTarget(id, row.kind, row.derivation, row.rank)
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
                .map { plans.catalog.packOf(it) }
                .distinct()
                .map { models.state(it) }
        val installed = states.filterIsInstance<Models.State.On>()
        if (installed.size != states.size || !runtime.roles.containsAll(pass.models.map { it.role })) return null
        val installs = installed.map { it.installedAt }
        if (heldBack[pass.id] == installs) return null
        val files =
            pass.models.associateWith { model ->
                installed.single { it.pack == plans.catalog.packOf(model) }.files.getValue(model.role)
            }
        if (!pass.models.all { runtime.supports(it.role, files.getValue(it)) }) return null
        return Target(pass, files, installs)
    }

    private data class TargetRow(val kind: String, val derivation: String, val rank: Long)

    private fun Target.row() = TargetRow(pass.kind.dbValue, pass.derivation, pass.rank.toLong())

    private fun holdBack(target: Target, outcome: PassResult.Unloadable) {
        heldBack[target.pass.id] = target.installs
        catalog.analysisQueries.dropAnalysisTarget(target.pass.id.value)
        unloadable(plans.catalog.packOf(outcome.model), outcome.detail)
    }

    companion object {
        /** Bump when our face pre-processing (decoding, cropping, alignment, what is kept) changes. */
        const val FACES_VERSION = 3L

        /** Bump when our image-vector pre-processing changes: photos are encoded again into a new [ImageSet]. */
        const val IMAGE_VERSION = 1L

        const val MEMORY_MARGIN = 64L shl 20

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

/** The photos due now. Finding them reads every photo, however few are asked for. */
private class DuePhotos(
    private val catalog: CatalogDatabase,
    private val clock: Clock,
    private val phoneReadable: () -> Boolean,
) {
    fun lowestPass(): PassId? =
        catalog.analysisQueries
            .lowestDuePass(clock.millis(), phoneReadable())
            .executeAsOneOrNull()
            ?.let(::passOf)

    /** Newest first, as many as a slice gets through, so that many batches come of one look. */
    fun page(pass: PassId, atLeast: Int): List<DueForPass> =
        catalog.analysisQueries
            .dueForPass(pass.value, clock.millis(), phoneReadable(), maxOf(atLeast, PAGE).toLong())
            .executeAsList()

    /** Whether photos wait out a failed attempt and none is due beside them. */
    fun allWaiting(): Boolean =
        anyWaiting() && !catalog.analysisQueries.anyDueForAnalysis(clock.millis()).executeAsOne()

    fun nextAttempt(): Instant? =
        if (!anyWaiting()) {
            null
        } else {
            catalog.analysisQueries
                .analysisNextAttempt(clock.millis(), phoneReadable())
                .executeAsOneOrNull()
                ?.next_at
                ?.let(Instant::ofEpochMilli)
        }

    /** Usually none, which spares a look at every photo. */
    private fun anyWaiting(): Boolean = catalog.analysisQueries.anyAnalysisWaiting(clock.millis()).executeAsOne()

    private companion object {
        const val PAGE = 512
    }
}

internal class AnalysisCounts(private val catalog: CatalogDatabase, private val phoneReadable: () -> Boolean) {
    fun now(): Map<PassId, PassCount> =
        byPass(catalog.analysisQueries.analysisCountsByPass(phoneReadable()).executeAsList())

    fun left(pass: PassId): Int =
        catalog.analysisQueries
            .analysisLeft(pass.value)
            .executeAsOne()
            .toInt()

    /** Its models load, and every photo the app can see was tried. */
    fun triedAll(pass: PassId): Boolean =
        catalog.analysisQueries.analysisTriedAll(pass.value, phoneReadable()).executeAsOne()

    /**
     * What [read] makes of the counts, at each change. Paced: the query reads every photo's due passes and attempts,
     * so run on every change it kept a core busy.
     */
    fun <T> changes(read: (Map<PassId, PassCount>) -> T): Flow<T> =
        catalog.analysisQueries
            .analysisCountsByPass(true)
            .asFlow()
            // Paced before the query runs, so changes meanwhile cost one run, not one each.
            .conflate()
            .transform {
                emit(it)
                delay(COUNTS_EVERY.toMillis())
            }
            // Run afresh each time, as photo access may have changed since the flow began.
            .map { withContext(Dispatchers.IO) { read(now()) } }
            .distinctUntilChanged()

    private fun byPass(rows: List<AnalysisCountsByPass>): Map<PassId, PassCount> =
        rows
            .mapNotNull { row ->
                passOf(row.pass)?.let { it to PassCount(row.left_count.toInt(), row.done_count.toInt()) }
            }.toMap()
}

/** A batch moves a large library's bar only a fraction of a percent. */
private val COUNTS_EVERY: Duration = Duration.ofSeconds(5)

private fun passOf(value: String): PassId? = PassId.entries.firstOrNull { it.value == value }

/** A photo's pixels for analysis: its kept master when ready, else the phone's own file. Never a download. */
internal class PhotoPixels(
    /** Null when no master is kept or its file is gone; never `SourceFailed`. */
    private val keptMaster: (String) -> OpenedMaster?,
    val askAgain: (String) -> Unit,
    private val decoder: PixelDecoder,
    private val originals: PhoneOriginals,
    private val catalog: CatalogDatabase,
) {
    sealed interface Photo {
        class Decoded(val pixels: Pixels) : Photo

        /** No kept master to read, and not the phone's own photo. */
        data object Missing : Photo

        /**
         * A kept master that won't decode or was found undecodable, or a phone original Android read and
         * couldn't decode.
         */
        data object Unreadable : Photo

        /** A phone original Android won't give now. */
        data object Unavailable : Photo
    }

    val phoneReadable: Boolean get() = originals.readable

    fun decode(contentKey: String, longSide: Int): Photo {
        val master = keptMaster(contentKey)
        if (master is OpenedMaster.Ready) return decoded(decoder.decode(master.file, longSide))
        val phoneId = catalog.previewQueries.phoneIdOf(contentKey)
        if (phoneId == null) return if (master == null) Photo.Missing else Photo.Unreadable
        return when (val original = originals.decode(phoneId, longSide)) {
            is PhoneOriginals.Original.Decoded -> Photo.Decoded(original.pixels)
            PhoneOriginals.Original.Undecodable -> Photo.Unreadable
            PhoneOriginals.Original.Unavailable -> Photo.Unavailable
        }
    }

    private fun decoded(pixels: Pixels?): Photo = pixels?.let(Photo::Decoded) ?: Photo.Unreadable
}

data class PassCount(val left: Int, val done: Int) {
    val total get() = left + done
}

data class Progress(val left: Int, val total: Int, val firstPassDone: Boolean)

// Java priority 4 is ART's background level (nice 10), so analysis takes only the CPU the UI leaves.
// FaceGraph's helpers copy it, and ONNX Runtime's pool threads take the opening thread's nice value.
internal fun backgroundThread(name: String) =
    Executors
        .newSingleThreadExecutor { task ->
            Thread(task, name).apply {
                priority = Thread.NORM_PRIORITY - 1
                isDaemon = true
            }
        }.asCoroutineDispatcher()
