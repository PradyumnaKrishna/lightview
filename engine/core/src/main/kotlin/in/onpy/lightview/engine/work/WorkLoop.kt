// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work

import `in`.onpy.lightview.engine.common.Basics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * How a background job runs the lanes.
 *
 * @property only the lanes it runs.
 * @property failures runs in a row before this one that met a failure that passes ([FollowUp.failures]).
 * @property goesOn its job comes back by itself for what it left or failed at, so only waits get follow-ups.
 */
data class BackgroundRun(
    val deadline: Instant,
    val turn: Pipeline.Turn,
    val systemJob: Boolean = false,
    val only: Set<Lane> = Lane.entries.toSet(),
    val failures: Int = 0,
    val goesOn: Boolean = false,
)

/** Runs the [lanes]: in the open app one loop each, in a background job all at once until its deadline. */
class WorkLoop internal constructor(
    private val lanes: Lanes,
    private val asks: LaneAsks,
    private val runs: LaneRuns,
    // What may have changed while the app was away is looked at again.
    private val opened: () -> Unit,
    // What was to wait for the user to finish has nothing more to wait for.
    private val leaving: () -> Unit,
    private val basics: Basics,
    private val scope: CoroutineScope,
) {
    private val clock = basics.clock

    private val log = basics.log

    val inFront: Boolean get() = asks.inFront

    /** What [WorkRequests.askPhone] asked, for the platform's phone watch; one collector. */
    val phoneAsked: Flow<Unit> get() = asks.phoneAsked

    init {
        scope.launch {
            asks.analysisAsked.consumeEach {
                queueAnalysisLogged(RunOutcome.More(StageId.Analysis), "engine job failed")
            }
        }
    }

    /**
     * Runs [run]'s lanes until its deadline. [show] gets the lanes' status while they run. [worked] turns true
     * once a slice ends done or with more left, as one let through a pause does. [finished] gets the
     * outcomes and what the slices noted, before the follow-ups are queued; each slice is also logged as
     * it ends, as a frozen process never reaches the end.
     */
    suspend fun runInBackground(
        run: BackgroundRun,
        show: (PipelineStatus) -> Unit,
        worked: AtomicBoolean = AtomicBoolean(),
        finished: (LaneOutcomes, notes: String?) -> Unit,
    ): LaneOutcomes =
        coroutineScope {
            val shown = launch { lanes.status.collect(show) }
            val slices = mutableListOf<String>()
            val outcomes: LaneOutcomes
            try {
                outcomes =
                    withContext(basics.io) {
                        lanes.run(run.deadline, run.turn, run.systemJob, only = run.only) { stage, slice ->
                            if (slice == Pipeline.Slice.Done || slice == Pipeline.Slice.More) worked.set(true)
                            val note = note(stage, slice)
                            synchronized(slices) { slices += note }
                            log.debug("background: $note")
                        }
                    }
            } finally {
                shown.cancel()
                asks.wakeUp()
            }
            finished(
                outcomes,
                (slices.distinct() + outcomes.values.mapNotNull(::waits)).joinToString(" · ").ifEmpty { null },
            )
            withContext(basics.io) {
                val left =
                    if (run.goesOn) {
                        outcomes.filterValues { it !is RunOutcome.Retry && it !is RunOutcome.More }
                    } else {
                        outcomes
                    }
                queueFollowUps(left, queueAnalysis = !run.systemJob, run.failures)
            }
            outcomes
        }

    /**
     * As the app leaves, background runs are queued then, not when the loops end: a cancelled run
     * finishes its file first and the process may be frozen before then, still holding its lane.
     * The queued job unfreezes the process, so the file ends.
     */
    fun appLeft() {
        scope.launch {
            leaving()
            queueFollowUps(lanes.left())
        }
    }

    // None while the app is in front, so a job's run neither chains another nor comes back while
    // the app is open; the app's loops queue the follow-ups as it leaves.
    private fun queueFollowUps(outcomes: LaneOutcomes, queueAnalysis: Boolean = true, failures: Int = 0) {
        val rules = lanes.rules()
        // Analysis's own job even with the app in front, as only that job runs it.
        outcomes[StageId.Analysis.lane]?.takeIf { queueAnalysis }?.let {
            runs.analysisAfter(it, rules.power(StageId.Analysis) == Power.Charging, clock.instant())
        }
        if (inFront) return
        (nextRequest(outcomes.values, rules, clock.instant(), failures) as? Next.FollowUps)?.let(runs::after)
    }

    suspend fun queueAnalysisAfter(outcome: RunOutcome, finishing: Int? = null) =
        withContext(basics.io) {
            runs.analysisAfter(
                outcome,
                lanes.rules().power(StageId.Analysis) == Power.Charging,
                clock.instant(),
                finishing,
            )
        }

    private suspend fun queueAnalysisLogged(outcome: RunOutcome, failure: String = "analysis job not queued") {
        try {
            queueAnalysisAfter(outcome)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.error(failure, e)
        }
    }

    // Never a file's name.
    private fun note(stage: StageId, slice: Pipeline.Slice): String =
        when (slice) {
            Pipeline.Slice.Done -> "${stage.name} done"
            Pipeline.Slice.More -> "${stage.name}, more left"
            is Pipeline.Slice.Waiting -> "${stage.name} waiting: ${slice.why::class.simpleName}"
            is Pipeline.Slice.Problem -> "${stage.name}: ${slice.note}"
        }

    private fun waits(outcome: RunOutcome): String? =
        when (outcome) {
            RunOutcome.Busy -> {
                "waited for the run under way"
            }

            is RunOutcome.WaitFor -> {
                (
                    outcome.waits.map { (stage, wait) -> "${stage.name} waits: ${wait::class.simpleName}" } +
                        outcome.later.keys.map { "${it.name} held back" }
                ).joinToString()
            }

            else -> {
                null
            }
        }

    /**
     * Runs [opened], then every lane while the app is open, until cancelled, as the open app has no job quota
     * and is the surest window the platform gives. A change of network wakes the lanes.
     */
    suspend fun whileOpen(phone: Flow<PhoneState>) =
        coroutineScope {
            opened()
            launch {
                phone
                    .map { it.network }
                    .distinctUntilChanged()
                    .drop(1)
                    .collect { asks.wakeUp() }
            }
            for ((lane, pipeline) in lanes.pipelines) launch { laneWhileOpen(lane, pipeline) }
        }

    private suspend fun laneWhileOpen(lane: Lane, pipeline: Pipeline) {
        while (true) {
            // Taken before the run, so a wake during it starts the next at once.
            val seen = asks.wakes.value
            var sliced = false
            val outcome =
                try {
                    pipeline.run(Instant.MAX, Pipeline.Turn.Queue, appRun = true) { stage, slice ->
                        sliced = true
                        log.debug("app: ${note(stage, slice)}")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Stages' own failures stay in the pipeline; this is the loop's (the phone's
                    // state unreadable): the loop waits and looks again.
                    log.error("app's run of $lane failed", e)
                    RunOutcome.Retry()
                }
            if (sliced) log.debug("app run of $lane ended: $outcome")
            if (lane == StageId.Analysis.lane) queueAnalysisLogged(outcome)
            if (outcome !is RunOutcome.More) {
                // A job holding the lane wakes the loops as it ends; looking soon covers one that doesn't.
                val rest = if (outcome == RunOutcome.Busy) BUSY_RETRY else OPEN_IDLE
                withTimeoutOrNull(rest) { asks.wakes.first { it != seen } }
            }
        }
    }

    private companion object {
        val OPEN_IDLE = 1.minutes

        val BUSY_RETRY = 5.seconds
    }
}
