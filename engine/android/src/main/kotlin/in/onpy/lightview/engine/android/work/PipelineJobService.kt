// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.work

import android.app.job.JobParameters
import android.os.Build
import `in`.onpy.lightview.engine.android.LightViewEngine
import `in`.onpy.lightview.engine.android.appScope
import `in`.onpy.lightview.engine.android.diagnostics.Reliability
import `in`.onpy.lightview.engine.android.diagnostics.RunTrigger
import `in`.onpy.lightview.engine.android.platform.EngineLog
import `in`.onpy.lightview.engine.android.startedEngine
import `in`.onpy.lightview.engine.data.db.LocalStorage
import `in`.onpy.lightview.engine.work.BackgroundRun
import `in`.onpy.lightview.engine.work.Lane
import `in`.onpy.lightview.engine.work.LaneOutcomes
import `in`.onpy.lightview.engine.work.Pipeline
import `in`.onpy.lightview.engine.work.RunOutcome
import `in`.onpy.lightview.engine.work.WorkLoop
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * How one start runs the lanes.
 *
 * @property userStarted the user asked for it, so it shows a notification, and what its pass leaves is
 *   the same job's to go on with.
 * @property failures see [in.onpy.lightview.engine.work.FollowUp.failures].
 */
class JobRun internal constructor(
    val trigger: RunTrigger,
    val pass: Duration,
    val turn: Pipeline.Turn,
    val userStarted: Boolean = false,
    val systemJob: Boolean = false,
    val only: Set<Lane> = Lane.entries.toSet(),
    val failures: Int = 0,
)

/** Runs the lanes, shown in a notification and logged. */
abstract class PipelineJobService : EngineJobService() {
    private class Execution(val run: JobRun, val notification: WorkNotification) {
        val log = AtomicReference<Reliability.Run?>()

        val worked = AtomicBoolean()
    }

    private val executions = ConcurrentHashMap<Int, Execution>()

    protected abstract fun runOf(params: JobParameters): JobRun

    // The system still holds the start here, and the service may be unbound right after.
    protected open suspend fun ranTo(outcomes: LaneOutcomes, job: Int) = Unit

    override fun starting(params: JobParameters) {
        val execution = Execution(runOf(params), WorkNotification(this))
        val shown = execution.notification
        if (execution.run.userStarted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            shown.required = true
            setNotification(params, shown.id, shown.build(), JOB_END_NOTIFICATION_POLICY_DETACH)
        }
        executions[params.jobId] = execution
        JobIds.slotsOf(params.jobId)?.running?.add(params.jobId)
    }

    override fun ending(params: JobParameters) {
        executions.remove(params.jobId)?.notification?.dismiss()
    }

    // Until then the system still names the start among the waiting jobs.
    override fun released(params: JobParameters, stopped: Boolean) {
        JobIds.slotsOf(params.jobId)?.running?.remove(params.jobId)
    }

    override suspend fun run(params: JobParameters): Boolean {
        val execution = executions[params.jobId] ?: return false
        val run = execution.run
        try {
            val engine = applicationContext.startedEngine()
            execution.log.set(engine.reliability.begin(run.trigger, foreground = run.userStarted))
            if (run.joins(engine)) {
                execution.log.getAndSet(null)?.finish(Reliability.Outcome.Done, "joined the run under way")
                return false
            }
            val outcomes =
                execution.log.get()!!.let {
                    engine.work.runLogged(run, it, execution.notification, execution.worked)
                }
            execution.log.set(null)
            withContext(NonCancellable) {
                try {
                    ranTo(outcomes, params.jobId)
                } catch (e: Exception) {
                    EngineLog.error("job's next start not queued", e)
                }
            }
            return run.userStarted && outcomes.values.any { it is RunOutcome.Retry || it is RunOutcome.More }
        } catch (e: CancellationException) {
            // A stop while the run was being begun found none to finish.
            execution.log.getAndSet(null)?.finish(Reliability.Outcome.Stopped)
            throw e
        } catch (e: Exception) {
            failed(execution.log.getAndSet(null), e)
            return true
        }
    }

    // The open app's loops and the user's own job do the same work with no quota: waiting for a lane they
    // hold would only spend it. Sync's own run is short, and its lane is mostly free.
    private fun JobRun.joins(engine: LightViewEngine) =
        !userStarted && !systemJob && only.size > 1 && engine.lanes.busy &&
            (engine.work.inFront || TransferJobs.running)

    // Logged off the main thread, where a catalog transaction holding the database could stall it, and in
    // the app's scope, as onDestroy may cancel the job's before the write runs.
    override fun stopped(params: JobParameters): Boolean {
        val execution = executions[params.jobId] ?: return true
        val log = execution.log.getAndSet(null) ?: return true
        val worked = execution.worked.get()
        // Only the parameters of the stop hold its reason.
        val reason = Reliability.stopReason(params.stopReason)
        applicationContext.appScope.launch {
            val paused =
                runCatching {
                    applicationContext
                        .startedEngine()
                        .settings.value.work.downloadsPaused
                }.getOrDefault(false)
            // A run that did work let through the pause was stopped, not held by it.
            log.finish(if (paused && !worked) Reliability.Outcome.Paused else Reliability.Outcome.Stopped, reason)
        }
        return true
    }
}

/** A background run of the lanes, shown in [notification] and logged in [log]. */
internal suspend fun WorkLoop.runLogged(
    run: JobRun,
    log: Reliability.Run,
    notification: WorkNotification,
    worked: AtomicBoolean = AtomicBoolean(),
): LaneOutcomes =
    runInBackground(
        BackgroundRun(Instant.now().plus(run.pass), run.turn, run.systemJob, run.only, run.failures, run.userStarted),
        notification::show,
        worked,
    ) { outcomes, notes ->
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

private fun failed(run: Reliability.Run?, e: Exception) {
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

// Under JobScheduler's ten-minute limit, which applies in the foreground too. Each timeout counts
// against the app (Android 16+), and past a few a day it stops honouring the battery exemption.
internal val JOB_PASS: Duration = Duration.ofMinutes(8)
