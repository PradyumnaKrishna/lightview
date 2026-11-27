// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.pipeline

import `in`.onpy.lightview.engine.budget.DownloadBudget
import `in`.onpy.lightview.engine.budget.Reservation
import `in`.onpy.lightview.engine.io.LocalStorage
import `in`.onpy.lightview.engine.io.counting
import `in`.onpy.lightview.engine.metadata.StopReason
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.ReadPattern
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.cause
import `in`.onpy.lightview.engine.source.check
import `in`.onpy.lightview.engine.work.Activity
import `in`.onpy.lightview.engine.work.WorkAttempts
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

interface Stage<I, R> {
    /** What the items' attempts count against. */
    val attempts: WorkAttempts.Stage

    /** How the items show on the Activity page. */
    val activity: Activity.Stage

    /** Who [item] is, for attempts and Activity. */
    fun about(item: I): About

    /**
     * What [item] needs, from kept data and the catalog alone: a result now, or a read.
     * Called again when the item had to wait for the budget.
     */
    fun plan(item: I): Plan<R>

    /** Runs once per batch, after its kept data is written. */
    fun record(batch: List<Pair<I, R>>) = Unit

    /** False when another fetch holds [item]; it is left to that one. */
    fun claim(item: I): Boolean = true

    /** Gives [item] back after [claim]; whatever happened to it. */
    fun release(item: I) = Unit

    /** How a result shows on the Activity page. */
    fun shown(result: R): Pair<Activity.Outcome, Activity.Why?> = Activity.Outcome.Done to null

    /** An item's identity: the content its attempt is for, its asset, and its name for the user. */
    data class About(val contentKey: String, val assetId: String, val name: String)

    /** What one item needs; see [plan]. */
    sealed interface Plan<out R> {
        /** Settled from kept data: no read. */
        class Ready<R>(val result: R) : Plan<R>

        /** [read] runs on the read dispatcher, so it must touch no database. */
        class Read<R>(val bytes: Long, val read: (source: MediaSource, work: Activity.Work) -> Fetched<R>) : Plan<R>
    }

    /** What a read gave, before anything is kept. */
    sealed interface Fetched<out R> {
        /** [keep] runs on the runner's coroutine, in item order. */
        class Got<R>(val keep: () -> R) : Fetched<R>

        class Failed(val error: SourceError, val detail: String?) : Fetched<Nothing>
    }
}

/**
 * Owns what every stage must get right:
 * - each begun attempt is finished, failed (a per-file error while the source still answers
 *   [MediaSource.check]) or refunded (source down, budget refused, stopped, storage full), so a
 *   pause costs no file anything while a crash stays counted against the file in flight;
 * - each read reserves its bytes first, so reads side by side never overshoot the budget;
 * - a stalled read ends as [SourceError.ReadFailed] from the source, never a verdict on the file;
 * - a claim is released exactly once;
 * - results are kept, then recorded, in item order on the caller's coroutine.
 */
class StageRunner(
    private val attempts: WorkAttempts,
    private val activity: Activity,
    private val storage: LocalStorage = LocalStorage.Unchecked,
    private val parallel: Int,
    private val readDispatcher: CoroutineDispatcher,
) {
    /**
     * A null [budget] reads without limit or count.
     *
     * @param due the next items, leaving out [due]'s argument: assets claimed elsewhere in
     *   this run. Items already tried in this run must not come back (attempts defer them).
     * @param sourceOf the source an item is read from.
     * @param onSettled called after each item with its result, or null for a failure of its own.
     */
    suspend fun <I, R> run(
        stage: Stage<I, R>,
        due: (skipped: Set<String>) -> List<I>,
        sourceOf: (I) -> MediaSource,
        budget: DownloadBudget?,
        keepGoing: suspend () -> Boolean = { true },
        onSettled: (R?) -> Unit = {},
    ): StageReport<R> {
        val results = mutableListOf<R>()
        var failed = 0
        val skipped = mutableSetOf<String>()
        while (true) {
            val batch = due(skipped)
            if (batch.isEmpty()) return StageReport(results, failed, StopReason.Done)
            val settled = mutableListOf<Pair<I, R>>()
            var stop: StopReason? = null
            coroutineScope {
                val inFlight = ArrayDeque<Flight<I, R>>()

                suspend fun settleOldest() {
                    val flight = inFlight.first()
                    val about = stage.about(flight.item)
                    val outcome: Outcome<R> =
                        try {
                            when (val read = flight.read?.await()) {
                                null -> {
                                    Outcome.Done(flight.ready!!)
                                }

                                else -> {
                                    // Whatever the outcome, the bytes it read were downloaded.
                                    flight.reservation?.settle()
                                    when {
                                        flight.reservation?.refused == true -> Outcome.OverBudget
                                        read is Stage.Fetched.Failed -> Outcome.SourceFailed(read.error, read.detail)
                                        else -> Outcome.Done((read as Stage.Fetched.Got<R>).keep())
                                    }
                                }
                            }
                        } finally {
                            flight.release(stage)
                        }
                    inFlight.removeFirst()
                    flight.work?.let { work ->
                        val (shown, detail) =
                            when (outcome) {
                                is Outcome.Done -> {
                                    stage.shown(outcome.result)
                                }

                                is Outcome.SourceFailed -> {
                                    Activity.Outcome.Failed to Activity.Why.Source(outcome.error.cause)
                                }

                                Outcome.OverBudget -> {
                                    Activity.Outcome.Stopped to Activity.Why.DailyLimit
                                }
                            }
                        work.finish(shown, detail)
                    }
                    when (outcome) {
                        is Outcome.Done -> {
                            settled += flight.item to outcome.result
                            results += outcome.result
                            onSettled(outcome.result)
                        }

                        Outcome.OverBudget -> {
                            this@StageRunner.attempts.refund(stage.attempts, about.contentKey)
                            stop = stop ?: StopReason.BudgetSpent
                        }

                        is Outcome.SourceFailed -> {
                            // After a stop, a failure says nothing about its file either.
                            val sourceDown =
                                if (stop == null) blame(stage, about, outcome, sourceOf(flight.item)) else outcome.error
                            if (sourceDown != null) {
                                this@StageRunner.attempts.refund(stage.attempts, about.contentKey)
                                stop = stop ?: StopReason.SourceUnavailable(sourceDown)
                            } else {
                                failed++
                                onSettled(null)
                            }
                        }
                    }
                }

                // The reads in flight say nothing about their files.
                fun refundInFlight() =
                    inFlight.filter { it.read != null }.forEach {
                        this@StageRunner.attempts.refund(stage.attempts, stage.about(it.item).contentKey)
                        it.work?.finish(Activity.Outcome.Stopped)
                    }

                try {
                    for (item in batch) {
                        currentCoroutineContext().ensureActive()
                        if (!keepGoing()) {
                            stop = StopReason.TimeUp
                            break
                        }
                        storage.check()?.let { stop = StopReason.LocalResource(it) }
                        while (inFlight.count { it.read != null } >= parallel) settleOldest()
                        if (stop != null) break
                        if (!stage.claim(item)) {
                            skipped += stage.about(item).assetId
                            continue
                        }
                        var flight: Flight<I, R>?
                        try {
                            flight = start(stage, item, sourceOf, budget)
                            // Out of budget beside the reads in flight: they may settle below their reservations.
                            while (flight == null && inFlight.isNotEmpty() && stop == null) {
                                settleOldest()
                                flight = start(stage, item, sourceOf, budget)
                            }
                        } catch (e: Throwable) {
                            // Not queued yet, so nothing else gives its claim back.
                            stage.release(item)
                            throw e
                        }
                        if (flight == null) {
                            stage.release(item)
                            stop = stop ?: StopReason.BudgetSpent
                            break
                        }
                        if (flight.gone) {
                            stage.release(item)
                            continue
                        }
                        inFlight += flight
                        if (stop != null) break
                    }
                    while (inFlight.isNotEmpty()) settleOldest()
                } catch (e: CancellationException) {
                    // Stopped part-way. Any other exception is a crash, and stays counted
                    // against the file in flight.
                    refundInFlight()
                    throw e
                } catch (e: Exception) {
                    val full = LocalStorage.fullIn(e) ?: throw e
                    // The item being settled is still in flight, so it is refunded too.
                    refundInFlight()
                    stop = StopReason.LocalResource(full)
                } finally {
                    // A settled reservation also stops a read still running at its next read.
                    inFlight.forEach {
                        it.reservation?.settle()
                        it.release(stage)
                    }
                }
            }
            try {
                if (settled.isNotEmpty()) stage.record(settled)
            } catch (e: Exception) {
                val full = LocalStorage.fullIn(e) ?: throw e
                // Their kept data is written; the next pass records them from it.
                settled.forEach { (item, _) -> attempts.refund(stage.attempts, stage.about(item).contentKey) }
                results.subList(results.size - settled.size, results.size).clear()
                stop = stop.takeIf { it is StopReason.LocalResource } ?: StopReason.LocalResource(full)
            }
            stop?.let { return StageReport(results, failed, it) }
        }
    }

    /** Null when the read doesn't fit in today's budget. */
    private fun <I, R> kotlinx.coroutines.CoroutineScope.start(
        stage: Stage<I, R>,
        item: I,
        sourceOf: (I) -> MediaSource,
        budget: DownloadBudget?,
    ): Flight<I, R>? {
        val read =
            when (val plan = stage.plan(item)) {
                is Stage.Plan.Ready -> return Flight(item, ready = plan.result)
                is Stage.Plan.Read -> plan
            }
        val reservation = budget?.let { it.reserve(read.bytes.coerceAtLeast(0)) ?: return null }
        val about = stage.about(item)
        try {
            if (!attempts.begin(stage.attempts, about.contentKey, about.assetId)) {
                reservation?.settle()
                return Flight(item, gone = true)
            }
        } catch (e: Exception) {
            // A full catalog, say: nothing was read, so nothing is counted.
            reservation?.settle()
            throw e
        }
        val work = activity.start(stage.activity, about.assetId, about.name)
        val source = sourceOf(item)
        return Flight(
            item,
            work = work,
            reservation = reservation,
            read =
                async(readDispatcher) {
                    read(read, source, work, reservation)
                },
        )
    }

    /**
     * Runs [plan]'s read over [source] on this thread, metered within [reservation] when
     * there is one: the one way any stage's read is made, the user's own reads included.
     */
    fun <R> read(
        plan: Stage.Plan.Read<R>,
        source: MediaSource,
        work: Activity.Work,
        reservation: Reservation? = null,
    ): Stage.Fetched<R> {
        val metered =
            object : MediaSource by source {
                override fun open(locator: String, pattern: ReadPattern) =
                    source.open(locator, pattern).let { reservation?.meter(it) ?: it }.counting(work::read)
            }
        return try {
            plan.read(metered, work)
        } catch (e: SourceException) {
            Stage.Fetched.Failed(e.error, e.message)
        }
    }

    /**
     * Whether a source failure is the item's own: a per-file error while the source still
     * answers [MediaSource.check] is recorded against the file, which then waits out its
     * backoff. Returns the source's error when the source is at fault.
     */
    private suspend fun blame(
        stage: Stage<*, *>,
        about: Stage.About,
        failure: Outcome.SourceFailed,
        source: MediaSource,
    ): SourceError? {
        if (!failure.error.perFile) return failure.error
        withContext(readDispatcher) { source.check() }?.let { return it }
        attempts.fail(stage.attempts, about.contentKey, failure.error, failure.detail)
        return null
    }

    private class Flight<I, R>(
        val item: I,
        val ready: R? = null,
        val work: Activity.Work? = null,
        val reservation: Reservation? = null,
        val read: Deferred<Stage.Fetched<R>>? = null,
        val gone: Boolean = false,
    ) {
        private var released = false

        /** Once only: a second call could give back another run's claim. */
        fun release(stage: Stage<I, R>) {
            if (released) return
            released = true
            stage.release(item)
        }
    }

    private sealed interface Outcome<out R> {
        class Done<R>(val result: R) : Outcome<R>

        class SourceFailed(val error: SourceError, val detail: String?) : Outcome<Nothing>

        /** The budget refused a read part-way; it says nothing about the file. */
        data object OverBudget : Outcome<Nothing>
    }
}

/**
 * What a [StageRunner.run] did: every result, how many items failed on their own (they
 * wait out a backoff), and why it stopped.
 */
data class StageReport<R>(val results: List<R>, val failed: Int, val stop: StopReason)
