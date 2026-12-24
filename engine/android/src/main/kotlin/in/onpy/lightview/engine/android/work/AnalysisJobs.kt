// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.work

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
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

/**
 * The Analysis stage runs only in a job the system starts, whether the app is open or not, so it
 * keeps one pace: some OEM freezers stop long work started inside an already running process.
 */
internal object AnalysisJobs {
    private val slots = JobIds.ANALYSIS

    // Blocks; call on an IO thread.
    fun after(context: Context, outcome: RunOutcome, charging: Boolean, now: Instant, finishing: Int? = null) {
        val delay = jobDelay(StageId.Analysis, outcome, now) ?: return
        // The start under way queues the next as it ends.
        if (finishing == null && slots.running.isNotEmpty()) return
        val scheduler = context.getSystemService(JobScheduler::class.java)
        val queued =
            slots.queue(
                scheduler,
                now.plus(delay),
                finishing,
                fits = { it.isRequireCharging == charging },
            ) { id, extras ->
                JobInfo
                    .Builder(id, ComponentName(context, AnalysisJobService::class.java))
                    .setRequiresCharging(charging)
                    .setRequiresBatteryNotLow(true)
                    .setMinimumLatency(delay.toMillis())
                    .setExtras(extras)
                    // Kept across a reboot, so a first pass over the library goes on after one.
                    .setPersisted(true)
                    .setBackoffCriteria(BACKOFF.toMillis(), JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                    .heldLittle(charging)
                    .build()
            }
        val line = "analysis job in ${delay.seconds} s, charger $charging"
        if (queued) EngineLog.debug(line) else EngineLog.warn("$line: not queued")
    }

    // Blocks; call on an IO thread.
    fun chargingChanged(context: Context, charging: Boolean) {
        val scheduler = context.getSystemService(JobScheduler::class.java)
        val jobs = slots.ids.mapNotNull(scheduler::getPendingJob)
        if (jobs.none { it.isRequireCharging != charging }) return
        jobs.forEach { scheduler.cancel(it.id) }
        // Cancelled with its job, a start under way counts no more, though the system may still be stopping it.
        slots.running.clear()
        after(context, RunOutcome.More(StageId.Analysis), charging, Instant.now())
    }

    private val BACKOFF: Duration = Duration.ofMinutes(1)
}

// Only a failure asks for a reschedule: what a pass left is queued afresh under the other ID, so
// a long first pass never backs off and the new job never stops the one running.
class AnalysisJobService : PipelineJobService() {
    override fun runOf(params: JobParameters) =
        JobRun(RunTrigger.Analysis, JOB_PASS, Pipeline.Turn.Await, systemJob = true)

    override suspend fun ranTo(outcomes: LaneOutcomes, job: Int) {
        val media = outcomes[StageId.Analysis.lane] ?: return
        applicationContext.startedEngine().work.queueAnalysisAfter(media, finishing = job)
    }
}
