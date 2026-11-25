// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.work

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import `in`.onpy.lightview.engine.android.EngineLog
import `in`.onpy.lightview.engine.android.RunTrigger
import `in`.onpy.lightview.engine.android.startedEngine
import `in`.onpy.lightview.engine.pipeline.Pipeline
import `in`.onpy.lightview.engine.pipeline.RunOutcome
import `in`.onpy.lightview.engine.pipeline.StageId
import `in`.onpy.lightview.engine.pipeline.jobDelay
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean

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
     * under the user's [charging] switch. A start under way stays, as replacing it would stop
     * it, and so does a job waiting with the same switch that is due no later. With [replace],
     * the job is scheduled afresh whatever waits: the job's own next start, once it has
     * finished. Safe to call with the app in front: being started by the system is all
     * analysis needs. Blocks; call on an IO thread.
     */
    fun after(context: Context, outcome: RunOutcome, charging: Boolean, now: Instant, replace: Boolean = false) {
        val delay = jobDelay(StageId.Analysis, outcome, now) ?: return
        val due = now.plus(delay)
        val scheduler = context.getSystemService(JobScheduler::class.java)
        if (!replace) {
            // getPendingJob returns a running job too, so it can't tell one apart.
            if (running.get()) return
            val pending = scheduler.getPendingJob(JOB_ID)
            if (pending != null && pending.isRequireCharging == charging &&
                pending.extras.getLong(DUE, Long.MAX_VALUE) <= due.toEpochMilli()
            ) {
                return
            }
        }
        schedule(scheduler, context, charging, delay, due)
    }

    /**
     * Replaces the waiting job when the user's charging switch changed; a pass under way
     * stops within one photo and the new job takes over. Blocks; call on an IO thread.
     */
    fun chargingChanged(context: Context, charging: Boolean) {
        val scheduler = context.getSystemService(JobScheduler::class.java)
        val pending = scheduler.getPendingJob(JOB_ID) ?: return
        if (pending.isRequireCharging != charging) schedule(scheduler, context, charging, Duration.ZERO, Instant.now())
    }

    /** A start of the job runs now; it runs only in this process. */
    internal val running = AtomicBoolean()

    private fun schedule(scheduler: JobScheduler, context: Context, charging: Boolean, delay: Duration, due: Instant) {
        val job =
            JobInfo
                .Builder(JOB_ID, ComponentName(context, AnalysisJobService::class.java))
                .setRequiresCharging(charging)
                .setRequiresBatteryNotLow(true)
                .setMinimumLatency(delay.toMillis())
                // A latency counts from when its job was scheduled, so waiting jobs compare by this.
                .setExtras(PersistableBundle().apply { putLong(DUE, due.toEpochMilli()) })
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

    private const val DUE = "due"
}

/**
 * Runs the [AnalysisJobs] job: the pipeline for up to [JOB_PASS] as a system job, so the
 * Analysis stage may run, waiting for a run that holds the pipeline to end. Only a failure
 * asks the system to reschedule it (with backoff); what a pass left, more analysis included,
 * is queued afresh once this start has finished ([AnalysisJobs.after]), so a long first pass
 * never backs off and the new job never replaces the one running.
 */
class AnalysisJobService :
    PipelineJobService(RunTrigger.Analysis, foreground = false, JOB_PASS, Pipeline.Turn.Await, systemJob = true) {
    override fun executing(running: Boolean) = AnalysisJobs.running.set(running)

    // Queued before this start finishes: jobFinished only posts to the main thread, so a check
    // for a waiting job would find this start. Replacing it stops nothing: it is no longer current.
    override suspend fun ranTo(outcome: RunOutcome) =
        applicationContext.startedEngine().queueAnalysisAfter(outcome, replace = true)
}
