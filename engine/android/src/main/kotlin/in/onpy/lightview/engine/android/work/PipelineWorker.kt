// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import `in`.onpy.lightview.engine.android.LightViewEngine
import `in`.onpy.lightview.engine.android.diagnostics.Reliability
import `in`.onpy.lightview.engine.android.diagnostics.RunTrigger
import `in`.onpy.lightview.engine.android.platform.EngineLog
import `in`.onpy.lightview.engine.android.startedEngine
import `in`.onpy.lightview.engine.data.db.LocalStorage
import `in`.onpy.lightview.engine.work.LaneOutcomes
import `in`.onpy.lightview.engine.work.Pipeline
import `in`.onpy.lightview.engine.work.RunOutcome
import `in`.onpy.lightview.engine.work.WorkLoop
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException

/**
 * While another run holds a lane and the app is closed, it waits for that run, as the app's
 * cancelled run is still finishing its file. Still waiting after [Pipeline.AWAIT_LIMIT], it ends
 * as [RunOutcome.Busy] and comes back later, in case that run never queues its follow-up.
 */
class PipelineWorker(context: Context, params: WorkerParameters, private val engine: () -> LightViewEngine) :
    CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val notification = WorkNotification(applicationContext)
        var run: Reliability.Run? = null
        val worked = AtomicBoolean()
        return try {
            val engine = startedEngine(engine)
            if (engine.work.inFront && engine.lanes.busy) {
                withContext(Dispatchers.IO) {
                    engine.reliability
                        .begin(triggerOf(tags), foreground = false)
                        .finish(Reliability.Outcome.Done, "joined the run under way")
                }
                return Result.success()
            }
            run =
                withContext(Dispatchers.IO) {
                    engine.reliability.begin(triggerOf(tags), foreground = false)
                }
            val outcomes =
                engine.work.runLogged(
                    Instant.now().plus(JOB_PASS),
                    run,
                    notification,
                    Pipeline.Turn.Await,
                    // WorkManager may run a worker in-process, so analysis waits for its own job.
                    systemJob = false,
                    worked,
                )
            if (outcomes.values.any { it is RunOutcome.Retry }) Result.retry() else Result.success()
        } catch (e: CancellationException) {
            run?.let { stopped(it, Reliability.stopReason(stopReason), worked.get()) }
            throw e
        } catch (e: Exception) {
            failed(run, e)
            Result.retry()
        } finally {
            notification.dismiss()
        }
    }

    // A run that did work let through the pause was stopped, not held by it.
    private suspend fun stopped(run: Reliability.Run, reason: String, worked: Boolean) {
        // Read outside the worker's cancelled coroutine, whose IO switch would throw at once.
        val paused =
            withContext(NonCancellable) {
                runCatching {
                    startedEngine(engine)
                        .settings.value.work.downloadsPaused
                }.getOrDefault(false)
            }
        run.finish(if (paused && !worked) Reliability.Outcome.Paused else Reliability.Outcome.Stopped, reason)
    }
}

/** A background run of every lane, shown in [notification] and logged in [log]. */
internal suspend fun WorkLoop.runLogged(
    deadline: Instant,
    log: Reliability.Run,
    notification: WorkNotification,
    turn: Pipeline.Turn,
    systemJob: Boolean,
    worked: AtomicBoolean = AtomicBoolean(),
): LaneOutcomes =
    runInBackground(deadline, turn, systemJob, notification::show, worked) { outcomes, notes ->
        val all = outcomes.values
        // A run that did work let through the pause is told by what it did.
        log.finish(
            when {
                !worked.get() && all.any { it is RunOutcome.Paused } -> Reliability.Outcome.Paused
                all.any { it is RunOutcome.More } -> Reliability.Outcome.More
                all.any { it is RunOutcome.Retry } -> Reliability.Outcome.Waiting
                else -> Reliability.Outcome.Done
            },
            notes,
        )
    }

internal fun failed(run: Reliability.Run?, e: Exception) {
    val full = LocalStorage.fullIn(e)
    if (full == null) EngineLog.error("pipeline run failed", e)
    runCatching {
        run?.finish(
            if (full != null) Reliability.Outcome.Waiting else Reliability.Outcome.Failed,
            // The class only: a message may quote a name, and this reaches the log file.
            full?.let { "Storage full: ${it.detail}" } ?: e.javaClass.name,
        )
    }
}

internal fun trigger(trigger: RunTrigger) = "$TRIGGER${trigger.dbValue}"

private fun triggerOf(tags: Set<String>) = RunTrigger.entries.firstOrNull { trigger(it) in tags } ?: RunTrigger.Other

private const val TRIGGER = "trigger:"

// Under JobScheduler's ten-minute limit, which applies in the foreground too. Each timeout counts
// against the app (Android 16+), and past a few a day it stops honouring the battery exemption.
internal val JOB_PASS: Duration = Duration.ofMinutes(8)

internal val TRANSFER_JOB_PASS: Duration = Duration.ofMinutes(30)
