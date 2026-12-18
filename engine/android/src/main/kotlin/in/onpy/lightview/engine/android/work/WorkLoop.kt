// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.work

import android.content.Context
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import `in`.onpy.lightview.engine.android.START_GRACE
import `in`.onpy.lightview.engine.android.diagnostics.Reliability
import `in`.onpy.lightview.engine.android.engine
import `in`.onpy.lightview.engine.android.platform.EngineLog
import `in`.onpy.lightview.engine.android.work.Schedule
import `in`.onpy.lightview.engine.android.work.WorkNotification
import `in`.onpy.lightview.engine.system.status.NetworkClass
import `in`.onpy.lightview.engine.work.Lane
import `in`.onpy.lightview.engine.work.LaneOutcomes
import `in`.onpy.lightview.engine.work.Lanes
import `in`.onpy.lightview.engine.work.Pipeline
import `in`.onpy.lightview.engine.work.Power
import `in`.onpy.lightview.engine.work.Rules
import `in`.onpy.lightview.engine.work.RunOutcome
import `in`.onpy.lightview.engine.work.StageId
import `in`.onpy.lightview.engine.work.nextRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Clock
import java.time.Duration
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException

/** Runs the [lanes]: in the open app one loop each, in a background job all at once until its deadline. */
internal class WorkLoop(
    private val context: Context,
    private val lanes: Lanes,
    private val schedule: Schedule,
    private val rules: () -> Rules,
    private val network: () -> Flow<NetworkClass>,
    private val clock: Clock,
    private val start: suspend () -> Unit,
    private val opened: () -> Unit,
    private val scope: CoroutineScope,
) {
    // A count, not a channel: every lane's loop sees each wake.
    private val wakes = MutableStateFlow(0L)

    // As Android reports it the moment the app comes and goes, not when its loop ends, a file later.
    val inFront: Boolean
        get() =
            ProcessLifecycleOwner
                .get()
                .lifecycle.currentState
                .isAtLeast(Lifecycle.State.STARTED)

    fun wakeUp() {
        wakes.update { it + 1 }
    }

    /**
     * A stage only a scheduler job runs (analysis) gets that job, app open or not, and nothing else: a
     * request would only stop its lane's file for a look that can't run it. The rest the next run.
     */
    fun ask(stage: StageId) {
        if (stage.systemJob) {
            scope.launch { queueAnalysisAfter(RunOutcome.More(stage)) }
            return
        }
        lanes.request(stage)
        wakeUp()
        if (!inFront) scope.launch { schedule.runNow() }
    }

    // With the app closed, a background run is queued for then too, in case the process is frozen.
    fun askLater(stage: StageId, after: Duration) {
        scope.launch {
            if (!inFront) schedule.runNow(delay = after)
            delay(after.toMillis())
            ask(stage)
        }
    }

    // Each slice is logged as it ends, as a frozen process never reaches the end.
    suspend fun runInBackground(
        deadline: Instant,
        log: Reliability.Run,
        notification: WorkNotification,
        turn: Pipeline.Turn,
        systemJob: Boolean,
    ): LaneOutcomes =
        coroutineScope {
            val shown = launch { lanes.status.collect(notification::show) }
            val slices = mutableListOf<String>()
            val outcomes: LaneOutcomes
            try {
                outcomes =
                    withContext(Dispatchers.IO) {
                        lanes.run(deadline, turn, systemJob) { stage, slice ->
                            val note = note(stage, slice)
                            synchronized(slices) { slices += note }
                            EngineLog.debug("background: $note")
                        }
                    }
            } finally {
                shown.cancel()
                wakeUp()
            }
            val all = outcomes.values
            log.finish(
                when {
                    all.any { it is RunOutcome.Paused } -> Reliability.Outcome.Paused
                    all.any { it is RunOutcome.More } -> Reliability.Outcome.More
                    all.any { it is RunOutcome.Retry } -> Reliability.Outcome.Waiting
                    else -> Reliability.Outcome.Done
                },
                (slices.distinct() + all.mapNotNull(::waits)).joinToString(" · ").ifEmpty { null },
            )
            withContext(Dispatchers.IO) {
                queueFollowUps(outcomes, queueAnalysis = !systemJob)
            }
            outcomes
        }

    // None while the app is in front, so a worker's run neither chains another nor comes back while
    // the app is open; the app's loops queue the follow-ups as it leaves.
    private fun queueFollowUps(outcomes: LaneOutcomes, queueAnalysis: Boolean = true) {
        val rules = rules()
        // Analysis's own job even with the app in front, as only that job runs it.
        outcomes[StageId.Analysis.lane]?.takeIf { queueAnalysis }?.let {
            schedule.analysisAfter(it, rules.power(StageId.Analysis) == Power.Charging, clock.instant())
        }
        if (inFront) return
        // A retry comes back through the worker's own backoff.
        val next = outcomes.values.filter { it !is RunOutcome.Retry }
        if (next.isEmpty()) return
        schedule.after(nextRequest(next, rules, clock.instant()), replaceWaiting = next.any { it != RunOutcome.Busy })
    }

    suspend fun queueAnalysisAfter(outcome: RunOutcome, finishing: Int? = null) =
        withContext(Dispatchers.IO) {
            schedule.analysisAfter(
                outcome,
                rules().power(StageId.Analysis) == Power.Charging,
                clock.instant(),
                finishing,
            )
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

    // The open app has no job quota, so it is the surest window Android gives.
    private suspend fun workWhileOpen() =
        coroutineScope {
            launch { showWhileOpen() }
            for ((lane, pipeline) in lanes.pipelines) launch { laneWhileOpen(lane, pipeline) }
        }

    private suspend fun laneWhileOpen(lane: Lane, pipeline: Pipeline) {
        while (true) {
            // Taken before the run, so a wake during it starts the next at once.
            val seen = wakes.value
            var sliced = false
            val outcome =
                try {
                    pipeline.run(Instant.MAX, Pipeline.Turn.Queue, appRun = true) { stage, slice ->
                        sliced = true
                        EngineLog.debug("app: ${note(stage, slice)}")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Stages' own failures stay in the pipeline; this is the loop's (the phone's
                    // state unreadable): the loop waits and looks again.
                    EngineLog.error("app's run of $lane failed", e)
                    RunOutcome.Retry()
                }
            if (sliced) EngineLog.debug("app run of $lane ended: $outcome")
            if (lane == StageId.Analysis.lane) {
                try {
                    queueAnalysisAfter(outcome)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    EngineLog.error("analysis job not queued", e)
                }
            }
            if (outcome !is RunOutcome.More) {
                // A job holding the lane wakes the loops as it ends; looking soon covers one that doesn't.
                val rest = if (outcome == RunOutcome.Busy) BUSY_RETRY else OPEN_IDLE
                withTimeoutOrNull(rest.toMillis()) { wakes.first { it != seen } }
            }
        }
    }

    // One notification for every lane, kept a moment between runs so back-to-back runs don't flicker.
    private suspend fun showWhileOpen() {
        var shown: WorkNotification? = null
        try {
            lanes.status.collectLatest { status ->
                if (status.running != null) {
                    (shown ?: WorkNotification(context).also { shown = it }).show(status)
                } else {
                    delay(DISMISS_AFTER.toMillis())
                    shown?.dismiss()
                    shown = null
                }
            }
        } finally {
            shown?.dismiss()
        }
    }

    /**
     * As the app leaves, background runs are queued then, not when the loops end: a cancelled run
     * finishes its file first and the process may be frozen before then, still holding its lane.
     * The queued job unfreezes the process, so the file ends.
     */
    fun followTheApp() {
        scope.launch(Dispatchers.Main) {
            start()
            val lifecycle = ProcessLifecycleOwner.get().lifecycle
            lifecycle.addObserver(
                LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_STOP) scope.launch { queueFollowUps(lanes.left()) }
                },
            )
            delay(START_GRACE)
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                withContext(Dispatchers.IO) {
                    opened()
                    coroutineScope {
                        launch {
                            network()
                                .distinctUntilChanged()
                                .drop(1)
                                .collect { wakeUp() }
                        }
                        workWhileOpen()
                    }
                }
            }
        }
    }

    private companion object {
        val OPEN_IDLE: Duration = Duration.ofMinutes(1)

        val BUSY_RETRY: Duration = Duration.ofSeconds(5)

        val DISMISS_AFTER: Duration = Duration.ofSeconds(1)
    }
}
