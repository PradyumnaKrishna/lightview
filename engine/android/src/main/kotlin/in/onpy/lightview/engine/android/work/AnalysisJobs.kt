// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.work

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import `in`.onpy.lightview.engine.android.diagnostics.RunTrigger
import `in`.onpy.lightview.engine.android.platform.EngineLog
import `in`.onpy.lightview.engine.android.startedEngine
import `in`.onpy.lightview.engine.work.LaneOutcomes
import `in`.onpy.lightview.engine.work.Pipeline
import `in`.onpy.lightview.engine.work.RunOutcome
import `in`.onpy.lightview.engine.work.StageId
import `in`.onpy.lightview.engine.work.jobDelay
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/**
 * The Analysis stage runs only in a job the system starts, whether the app is open or not, so it
 * keeps one pace. Some OEM freezers stop long work started inside an already running process, and
 * WorkManager may run a worker in-process.
 */
object AnalysisJobs {
    // Two, as a start queues its next under the other: scheduling under the ID of a start the system
    // still holds (until its jobFinished) would stop that start.
    internal val JOB_IDS = listOf(TransferJobs.JOB_ID + 1, TransferJobs.JOB_ID + 2)

    // Blocks; call on an IO thread.
    fun after(context: Context, outcome: RunOutcome, charging: Boolean, now: Instant, finishing: Int? = null) {
        val delay = jobDelay(StageId.Analysis, outcome, now) ?: return
        val due = now.plus(delay)
        val scheduler = context.getSystemService(JobScheduler::class.java)
        if (finishing == null && running.isNotEmpty()) return
        val busy = running + listOfNotNull(finishing)
        // getPendingJob returns a running job too, so only the ID tells them apart.
        val waiting = JOB_IDS.filter { it !in busy }.firstNotNullOfOrNull(scheduler::getPendingJob)
        if (finishing == null && waiting != null && waiting.isRequireCharging == charging &&
            waiting.extras.getLong(DUE, Long.MAX_VALUE) <= due.toEpochMilli()
        ) {
            return
        }
        // Both IDs' starts run only after a process death; the one still running queues the next.
        val id = waiting?.id ?: JOB_IDS.firstOrNull { it !in busy } ?: return
        // Only one job waits: a second, left by a process that died, would be a start too many.
        if (busy.isEmpty()) JOB_IDS.filter { it != id }.forEach(scheduler::cancel)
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

    internal val running: MutableSet<Int> = ConcurrentHashMap.newKeySet()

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
        val line = "analysis job in ${delay.seconds} s, charger $charging"
        if (result == JobScheduler.RESULT_SUCCESS) EngineLog.debug(line) else EngineLog.warn("$line: not queued")
    }

    private val BACKOFF: Duration = Duration.ofMinutes(1)

    private const val DUE = "due"
}

// Only a failure asks for a reschedule: what a pass left is queued afresh under the other ID, so
// a long first pass never backs off and the new job never stops the one running.
class AnalysisJobService :
    PipelineJobService(RunTrigger.Analysis, foreground = false, JOB_PASS, Pipeline.Turn.Await, systemJob = true) {
    override fun executing(job: Int, running: Boolean) {
        if (running) AnalysisJobs.running.add(job) else AnalysisJobs.running.remove(job)
    }

    override suspend fun ranTo(outcomes: LaneOutcomes, job: Int) {
        val media = outcomes[StageId.Analysis.lane] ?: return
        applicationContext.startedEngine().work.queueAnalysisAfter(media, finishing = job)
    }
}
