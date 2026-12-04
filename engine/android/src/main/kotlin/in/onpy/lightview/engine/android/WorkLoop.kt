// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.content.Context
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import `in`.onpy.lightview.engine.android.work.Schedule
import `in`.onpy.lightview.engine.android.work.WorkNotification
import `in`.onpy.lightview.engine.library.NetworkClass
import `in`.onpy.lightview.engine.pipeline.Pipeline
import `in`.onpy.lightview.engine.pipeline.Rules
import `in`.onpy.lightview.engine.pipeline.RunOutcome
import `in`.onpy.lightview.engine.pipeline.StageId
import `in`.onpy.lightview.engine.pipeline.nextRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Clock
import java.time.Duration
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException

internal class WorkLoop(
    private val context: Context,
    private val pipeline: Pipeline,
    private val schedule: Schedule,
    private val rules: () -> Rules,
    private val network: () -> Flow<NetworkClass>,
    private val clock: Clock,
    private val start: suspend () -> Unit,
    private val opened: () -> Unit,
    private val scope: CoroutineScope,
) {
    private val wake = Channel<Unit>(Channel.CONFLATED)

    // As Android reports it the moment the app comes and goes, not when its loop ends, a file later.
    val inFront: Boolean
        get() =
            ProcessLifecycleOwner
                .get()
                .lifecycle.currentState
                .isAtLeast(Lifecycle.State.STARTED)

    fun wakeUp() {
        wake.trySend(Unit)
    }

    fun ask(stage: StageId) {
        pipeline.request(stage)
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

    /**
     * Each slice is logged as it ends, as a frozen process never reaches the end. A run whose
     * notification is required never analyses, as analysis would keep that notification up.
     */
    suspend fun runInBackground(
        deadline: Instant,
        log: Reliability.Run,
        notification: WorkNotification,
        turn: Pipeline.Turn,
        systemJob: Boolean,
    ): RunOutcome =
        coroutineScope {
            val shown = launch { pipeline.status.collect(notification::show) }
            val slices = mutableListOf<String>()
            val outcome: RunOutcome
            try {
                outcome =
                    withContext(Dispatchers.IO) {
                        pipeline.run(
                            deadline,
                            turn,
                            systemJob,
                            inFront = { inFront && !notification.required },
                        ) { stage, slice ->
                            val note = note(stage, slice)
                            slices += note
                            EngineLog.debug("background: $note")
                        }
                    }
            } finally {
                shown.cancel()
                wakeUp()
            }
            log.finish(
                when (outcome) {
                    is RunOutcome.Paused -> Reliability.Outcome.Paused
                    is RunOutcome.More -> Reliability.Outcome.More
                    RunOutcome.Retry -> Reliability.Outcome.Waiting
                    else -> Reliability.Outcome.Done
                },
                (slices.distinct() + listOfNotNull(waits(outcome))).joinToString(" · ").ifEmpty { null },
            )
            withContext(Dispatchers.IO) {
                if (outcome != RunOutcome.Retry) queueFollowUp(outcome, queueAnalysis = !systemJob)
            }
            outcome
        }

    // None while the app is in front, so a worker's run neither chains another nor comes back while
    // the app is open; the app's loop queues the follow-up as it leaves.
    private fun queueFollowUp(outcome: RunOutcome, queueAnalysis: Boolean = true) {
        val rules = rules()
        // Analysis's own job even with the app in front: the app's loop may leave it unfinished.
        if (queueAnalysis) schedule.analysisAfter(outcome, rules.analysisWhileCharging, clock.instant())
        if (inFront) return
        schedule.after(nextRequest(outcome, rules, clock.instant()), replaceWaiting = outcome != RunOutcome.Busy)
    }

    suspend fun queueAnalysisAfter(outcome: RunOutcome, finishing: Int? = null) =
        withContext(Dispatchers.IO) {
            schedule.analysisAfter(outcome, rules().analysisWhileCharging, clock.instant(), finishing)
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
    private suspend fun workWhileOpen() {
        // Kept across back-to-back runs so the notification doesn't flicker.
        var notification: WorkNotification? = null
        try {
            while (true) {
                val shown = notification ?: WorkNotification(context).also { notification = it }
                var sliced = false
                val outcome =
                    coroutineScope {
                        val showing = launch { pipeline.status.collect(shown::show) }
                        try {
                            pipeline.run(Instant.MAX, inFront = { inFront }, appRun = true) { stage, slice ->
                                sliced = true
                                EngineLog.debug("app: ${note(stage, slice)}")
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            // Stages' own failures stay in the pipeline; this is the loop's (the
                            // phone's state unreadable): the loop waits and looks again.
                            EngineLog.error("app's run failed", e)
                            RunOutcome.Retry
                        } finally {
                            showing.cancel()
                        }
                    }
                if (sliced) EngineLog.debug("app run ended: $outcome")
                try {
                    queueAnalysisAfter(outcome)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    EngineLog.error("analysis job not queued", e)
                }
                if (outcome !is RunOutcome.More) {
                    shown.dismiss()
                    notification = null
                    // A worker holding the pipeline wakes the loop as it ends; looking soon covers one that doesn't.
                    val rest = if (outcome == RunOutcome.Busy) BUSY_RETRY else OPEN_IDLE
                    withTimeoutOrNull(rest.toMillis()) { wake.receive() }
                }
            }
        } finally {
            notification?.dismiss()
        }
    }

    /**
     * As the app leaves, a background run is queued then, not when the loop ends: a cancelled run
     * finishes its file first and the process may be frozen before then, still holding the pipeline.
     * The queued job unfreezes the process, so the file ends.
     */
    fun followTheApp() {
        scope.launch(Dispatchers.Main) {
            start()
            val lifecycle = ProcessLifecycleOwner.get().lifecycle
            lifecycle.addObserver(
                LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_STOP) scope.launch { queueFollowUp(pipeline.left()) }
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
    }
}
