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
import java.util.concurrent.atomic.AtomicInteger

/**
 * The one way the Analysis stage runs: a JobScheduler job of its own, so the system starts
 * it, never a run inside an already running process. Samsung's freezer stops long work
 * started that way, and WorkManager may run a worker in-process when the app is alive, so
 * no worker counts ([StageId.Analysis] needs a system job). The job needs the charger when
 * the user's switch says so, and the battery not low; it needs no network.
 */
object AnalysisJobs {
    // Two, as a start queues its next under the other: scheduling under the ID of a start the system
    // still holds (until its jobFinished) would stop that start.
    internal val JOB_IDS = listOf(TransferJobs.JOB_ID + 1, TransferJobs.JOB_ID + 2)

    /**
     * Queues the job a run that ended in [outcome] leaves the Analysis stage ([jobDelay]),
     * under the user's [charging] switch. A start under way stays, and so does a job waiting
     * with the same switch that is due no later. A start [finishing] (its job ID) queues its own
     * next start under the other ID, replacing whatever waits there. Safe to call with the app in
     * front: being started by the system is all analysis needs. Blocks; call on an IO thread.
     */
    fun after(context: Context, outcome: RunOutcome, charging: Boolean, now: Instant, finishing: Int? = null) {
        val delay = jobDelay(StageId.Analysis, outcome, now) ?: return
        val due = now.plus(delay)
        val scheduler = context.getSystemService(JobScheduler::class.java)
        val busy = finishing ?: running.get().takeIf { it != NONE }
        if (finishing == null && busy != null) return
        // getPendingJob returns a running job too, so only the ID tells them apart.
        val waiting = JOB_IDS.filter { it != busy }.firstNotNullOfOrNull(scheduler::getPendingJob)
        if (finishing == null && waiting != null && waiting.isRequireCharging == charging &&
            waiting.extras.getLong(DUE, Long.MAX_VALUE) <= due.toEpochMilli()
        ) {
            return
        }
        val id = waiting?.id ?: JOB_IDS.first { it != busy }
        // Only one job waits: a second, left by a process that died, would be a start too many.
        if (busy == null) JOB_IDS.filter { it != id }.forEach(scheduler::cancel)
        schedule(scheduler, context, id, charging, delay, due)
    }

    // Blocks; call on an IO thread.
    fun chargingChanged(context: Context, charging: Boolean) {
        val scheduler = context.getSystemService(JobScheduler::class.java)
        val jobs = JOB_IDS.mapNotNull(scheduler::getPendingJob)
        if (jobs.none { it.isRequireCharging != charging }) return
        jobs.forEach { scheduler.cancel(it.id) }
        schedule(scheduler, context, JOB_IDS.first(), charging, Duration.ZERO, Instant.now())
    }

    internal val running = AtomicInteger(NONE)

    internal const val NONE = 0

    private fun schedule(
        scheduler: JobScheduler,
        context: Context,
        id: Int,
        charging: Boolean,
        delay: Duration,
        due: Instant,
    ) {
        val job =
            JobInfo
                .Builder(id, ComponentName(context, AnalysisJobService::class.java))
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
 * is queued afresh as this start finishes ([AnalysisJobs.after]), under the other job ID, so a
 * long first pass never backs off and the new job never stops the one running.
 */
class AnalysisJobService :
    PipelineJobService(RunTrigger.Analysis, foreground = false, JOB_PASS, Pipeline.Turn.Await, systemJob = true) {
    override fun executing(job: Int, running: Boolean) {
        if (running) AnalysisJobs.running.set(job) else AnalysisJobs.running.compareAndSet(job, AnalysisJobs.NONE)
    }

    override suspend fun ranTo(outcome: RunOutcome, job: Int) =
        applicationContext.startedEngine().queueAnalysisAfter(outcome, finishing = job)
}
