// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.work

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.PowerManager
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import `in`.onpy.lightview.engine.android.EngineLog
import `in`.onpy.lightview.engine.android.LightViewEngine
import `in`.onpy.lightview.engine.android.Reliability
import `in`.onpy.lightview.engine.android.RunTrigger
import `in`.onpy.lightview.engine.android.startedEngine
import `in`.onpy.lightview.engine.io.LocalStorage
import `in`.onpy.lightview.engine.pipeline.Pipeline
import `in`.onpy.lightview.engine.pipeline.RunOutcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException

/**
 * While another run holds the pipeline and the app is closed, it waits for that run, as the app's
 * cancelled run is still finishing its file. Still waiting after [Pipeline.AWAIT_LIMIT], it ends
 * as [RunOutcome.Busy] and comes back later, in case that run never queues its follow-up.
 */
class PipelineWorker(context: Context, params: WorkerParameters, private val engine: () -> LightViewEngine) :
    CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val notification = WorkNotification(applicationContext)
        var run: Reliability.Run? = null
        return try {
            val engine = startedEngine(engine)
            if (engine.work.inFront && engine.pipeline.busy) {
                withContext(Dispatchers.IO) {
                    engine.reliability
                        .begin(Reliability.Work.Pipeline, triggerOf(tags), foreground = false)
                        .finish(Reliability.Outcome.Done, "joined the run under way")
                }
                return Result.success()
            }
            val foreground = promoteIfAllowed(notification, engine.settings().workInForeground)
            run =
                withContext(
                    Dispatchers.IO,
                ) { engine.reliability.begin(Reliability.Work.Pipeline, triggerOf(tags), foreground) }
            val outcome =
                engine.work.runInBackground(
                    Instant.now().plus(JOB_PASS),
                    run,
                    notification,
                    Pipeline.Turn.Await,
                    // WorkManager may run a worker in-process: away from the app, analysis waits
                    // for its own job.
                    systemJob = false,
                )
            if (outcome == RunOutcome.Retry) Result.retry() else Result.success()
        } catch (e: CancellationException) {
            run?.let { stopped(it, Reliability.stopReason(stopReason)) }
            throw e
        } catch (e: Exception) {
            failed(run, e)
            Result.retry()
        } finally {
            notification.dismiss()
        }
    }

    private suspend fun stopped(run: Reliability.Run, reason: String) {
        // Read outside the worker's cancelled coroutine, whose IO switch would throw at once.
        val paused =
            withContext(NonCancellable) {
                runCatching { startedEngine(engine).settings().downloadsPaused }.getOrDefault(false)
            }
        run.finish(if (paused) Reliability.Outcome.Paused else Reliability.Outcome.Stopped, reason)
    }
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

// Only an app exempt from battery optimisation may start a foreground service from the background
// (Android 12+). A refusal, such as Android 15's daily dataSync limit, leaves it a normal job.
internal suspend fun CoroutineWorker.promoteIfAllowed(notification: WorkNotification, allowed: Boolean): Boolean {
    val power = applicationContext.getSystemService(PowerManager::class.java)
    if (!allowed || !power.isIgnoringBatteryOptimizations(applicationContext.packageName)) return false
    return try {
        setForeground(
            ForegroundInfo(notification.id, notification.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC),
        )
        notification.required = true
        true
    } catch (_: IllegalStateException) {
        // ForegroundServiceStartNotAllowedException, or the type's daily time used up.
        false
    }
}
