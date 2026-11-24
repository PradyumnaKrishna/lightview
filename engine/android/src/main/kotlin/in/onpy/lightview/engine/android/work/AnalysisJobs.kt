// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.work

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Build
import `in`.onpy.lightview.engine.android.EngineLog
import `in`.onpy.lightview.engine.android.Reliability
import `in`.onpy.lightview.engine.android.RunTrigger
import `in`.onpy.lightview.engine.android.startedEngine
import `in`.onpy.lightview.engine.pipeline.Pipeline
import `in`.onpy.lightview.engine.pipeline.RunOutcome
import `in`.onpy.lightview.engine.pipeline.StageId
import `in`.onpy.lightview.engine.pipeline.jobDelay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicReference

/**
 * The one way the Analysis stage runs: a JobScheduler job of its own, so the system starts
 * it, never a run inside an already running process. Samsung's freezer stops long work
 * started that way, and WorkManager may run a worker in-process when the app is alive, so
 * no worker counts ([StageId.Analysis] needs a system job). The job needs the charger when
 * the user's switch says so, and the battery not low; it needs no network.
 */
object AnalysisJobs {
    /** Clear of WorkManager's IDs, beside [TransferJobs]'. */
    internal const val JOB_ID = TransferJobs.JOB_ID + 1

    /**
     * Queues the job a run that ended in [outcome] leaves the Analysis stage ([jobDelay]),
     * under the user's [charging] switch. A job already waiting with the same switch that
     * starts no later stays, so asking again is cheap. With [replace], the job is scheduled
     * afresh whatever waits: the job's own next start, once it has finished. Safe to call
     * with the app in front: being started by the system is all analysis needs. Blocks; call
     * on an IO thread.
     */
    fun after(context: Context, outcome: RunOutcome, charging: Boolean, now: Instant, replace: Boolean = false) {
        val delay = jobDelay(StageId.Analysis, outcome, now) ?: return
        val scheduler = context.getSystemService(JobScheduler::class.java)
        val pending = scheduler.getPendingJob(JOB_ID)
        if (!replace && pending != null && pending.isRequireCharging == charging &&
            pending.minLatencyMillis <= delay.toMillis()
        ) {
            return
        }
        schedule(scheduler, context, charging, delay)
    }

    /**
     * Replaces the waiting job when the user's charging switch changed; a pass under way
     * stops within one photo and the new job takes over. Blocks; call on an IO thread.
     */
    fun chargingChanged(context: Context, charging: Boolean) {
        val scheduler = context.getSystemService(JobScheduler::class.java)
        val pending = scheduler.getPendingJob(JOB_ID) ?: return
        if (pending.isRequireCharging != charging) schedule(scheduler, context, charging, Duration.ZERO)
    }

    private fun schedule(scheduler: JobScheduler, context: Context, charging: Boolean, delay: Duration) {
        val job =
            JobInfo
                .Builder(JOB_ID, ComponentName(context, AnalysisJobService::class.java))
                .setRequiresCharging(charging)
                .setRequiresBatteryNotLow(true)
                .setMinimumLatency(delay.toMillis())
                // Kept across a reboot, so a first pass over the library goes on after one.
                .setPersisted(true)
                .setBackoffCriteria(BACKOFF.toMillis(), JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                .apply {
                    // Unplugged by the user's choice, Android's flexible scheduling (13 and later)
                    // would hold a default-priority job until the phone charges or idles: hours
                    // after the app leaves. A high-priority job isn't held so.
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        setPriority(if (charging) JobInfo.PRIORITY_DEFAULT else JobInfo.PRIORITY_HIGH)
                    }
                }.build()
        val result = scheduler.schedule(job)
        EngineLog.info(
            "analysis job in ${delay.seconds} s, charger $charging: ${result == JobScheduler.RESULT_SUCCESS}",
        )
    }

    /** Wait before a job a failure cut short runs again, doubling. */
    private val BACKOFF: Duration = Duration.ofMinutes(1)
}

/**
 * Runs the [AnalysisJobs] job: the pipeline for up to [JOB_PASS] as a system job, so the
 * Analysis stage may run, waiting for a run that holds the pipeline to end. Only a failure
 * asks the system to reschedule it (with backoff); what a pass left, more analysis included,
 * is queued afresh once this start has finished ([AnalysisJobs.after]), so a long first pass
 * never backs off and the new job never replaces the one running.
 */
class AnalysisJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The start the system has not stopped: only it calls [jobFinished]. */
    private val current = AtomicReference<Execution?>()

    private class Execution(val notification: WorkNotification) {
        lateinit var job: Job
        val run = AtomicReference<Reliability.Run?>()
    }

    override fun onStartJob(params: JobParameters): Boolean {
        val execution = Execution(WorkNotification(this))
        execution.job =
            scope.launch(start = CoroutineStart.LAZY) {
                var outcome: RunOutcome? = null
                var reschedule = false
                try {
                    val engine = applicationContext.startedEngine()
                    val log =
                        engine.reliability.begin(
                            Reliability.Work.Pipeline,
                            RunTrigger.Analysis,
                            foreground = false,
                        )
                    execution.run.set(log)
                    outcome =
                        engine.runInBackground(
                            Instant.now().plus(JOB_PASS),
                            log,
                            execution.notification,
                            Pipeline.Turn.Await,
                            systemJob = true,
                        )
                    execution.run.set(null)
                    reschedule = outcome == RunOutcome.Retry
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed(execution.run.getAndSet(null), e)
                    reschedule = true
                } finally {
                    execution.notification.dismiss()
                    if (current.compareAndSet(execution, null)) {
                        // The next start is queued before this one finishes: jobFinished only posts
                        // to the main thread, so the system still holds this start (a check for a
                        // waiting job would find it), and the service may be unbound right after.
                        // Replacing it stops nothing, as this start is no longer [current].
                        if (!reschedule && outcome != null) {
                            withContext(NonCancellable) {
                                // Nothing may escape this scope: it has no handler, and the process would end.
                                try {
                                    applicationContext.startedEngine().queueAnalysisAfter(outcome, replace = true)
                                } catch (e: Exception) {
                                    EngineLog.error("analysis job not queued again", e)
                                }
                            }
                        }
                        jobFinished(params, reschedule)
                    }
                }
            }
        current.set(execution)
        execution.job.start()
        return true
    }

    /** The system stopped the job (unplugged, a constraint lost): it is rescheduled. */
    override fun onStopJob(params: JobParameters): Boolean {
        val execution = current.getAndSet(null) ?: return true
        execution.job.cancel()
        execution.notification.dismiss()
        execution.run.getAndSet(null)?.let { log ->
            val reason = Reliability.stopReason(params.stopReason)
            CoroutineScope(Dispatchers.IO).launch { log.finish(Reliability.Outcome.Stopped, reason) }
        }
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
