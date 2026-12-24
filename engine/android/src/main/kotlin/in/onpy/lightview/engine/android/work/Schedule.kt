// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.work

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import `in`.onpy.lightview.engine.android.diagnostics.RunTrigger
import `in`.onpy.lightview.engine.android.platform.EngineLog
import `in`.onpy.lightview.engine.android.startedEngine
import `in`.onpy.lightview.engine.smart.ModelJobs
import `in`.onpy.lightview.engine.work.FollowNetwork
import `in`.onpy.lightview.engine.work.FollowUp
import `in`.onpy.lightview.engine.work.Lane
import `in`.onpy.lightview.engine.work.MobileData
import `in`.onpy.lightview.engine.work.Next
import `in`.onpy.lightview.engine.work.PERIODIC_EVERY
import `in`.onpy.lightview.engine.work.Pipeline
import `in`.onpy.lightview.engine.work.RunOutcome
import `in`.onpy.lightview.engine.work.Scheduler
import java.time.Duration
import java.time.Instant

/** Every background run of the app, model downloads included. */
interface BackgroundJobs :
    Scheduler,
    ModelJobs

/**
 * The app's jobs, scheduled directly: on battery Android gives a closed app ten minutes of jobs in
 * hours, and only here can a job say which of the platform's terms it runs on. What the user started
 * has no quota ([TransferJobs]), sync's few KB start at once on a quota of their own, and the rest
 * shares the quota, one run for each set of constraints, none waiting behind a stricter or a failing
 * one. The charger's periodic run catches Android lifting job quotas, usually overnight.
 */
class Schedule(private val context: Context) : BackgroundJobs {
    private val scheduler = context.getSystemService(JobScheduler::class.java)

    private val lanes = LaneJobs(context, scheduler)

    // The charger's run uses mobile data only when the switches allow it, never for a one-off grant,
    // which ends long before a periodic run.
    override fun followSettings(onMobile: Set<MobileData>) {
        clearWorkManager(context, scheduler)
        lanes.periodic(JobIds.PERIODIC, RunTrigger.Periodic, FollowNetwork.Connected, charging = false)
        val chargerOnMobile = onMobile.any { it == MobileData.Previews || it == MobileData.Backups }
        lanes.periodic(
            JobIds.CHARGER,
            RunTrigger.Charger,
            if (chargerOnMobile) FollowNetwork.Connected else FollowNetwork.Unmetered,
            charging = true,
        )
    }

    override fun runNow(delay: Duration) {
        lanes.followUp(FollowUp(FollowNetwork.Connected, charging = false, delay), RunTrigger.Asked)
    }

    override fun after(next: Next.FollowUps) {
        for (run in next.runs) {
            EngineLog.debug(
                "follow-up in ${run.delay.seconds} s, network ${run.network}, charger ${run.charging}" +
                    if (run.soon) ", soon" else "",
            )
            if (run.soon) lanes.soon() else lanes.followUp(run, RunTrigger.FollowUp)
        }
    }

    override fun ownerJob(unmetered: Boolean, estimatedBytes: Long?) {
        val started =
            TransferJobs.schedule(
                context,
                JobIds.TRANSFER,
                TransferJobService::class.java,
                unmetered,
                estimatedBytes,
            )
        if (!started) TransferJobs.scheduleExpedited(context, JobIds.NOW, WorkJobService::class.java)
    }

    /** [ModelJobs.start]. */
    override fun start(bytes: Long) {
        val service = ModelDownloadJobService::class.java
        val started = TransferJobs.schedule(context, JobIds.MODELS, service, unmetered = false, bytes)
        if (!started) TransferJobs.scheduleExpedited(context, JobIds.MODELS, service)
    }

    override fun resumeAfter(after: Duration) {
        scheduler.queue(
            JobInfo
                .Builder(JobIds.RESUME, ComponentName(context, ResumeJobService::class.java))
                .setMinimumLatency(after.coerceAtLeast(Duration.ZERO).toMillis())
                .setPersisted(true)
                .heldLittle(charging = false)
                .build(),
        )
    }

    override fun cancelResume() = scheduler.cancel(JobIds.RESUME)

    override fun analysisAfter(outcome: RunOutcome, chargingOnly: Boolean, now: Instant, finishing: Int?) =
        AnalysisJobs.after(context, outcome, chargingOnly, now, finishing)

    override fun analysisChargingChanged(chargingOnly: Boolean) = AnalysisJobs.chargingChanged(context, chargingOnly)
}

/** The runs of the lanes [WorkJobService] makes. */
private class LaneJobs(private val context: Context, private val scheduler: JobScheduler) {
    // Scheduling a periodic job again starts its period over, so one that already stands so stays.
    fun periodic(id: Int, trigger: RunTrigger, network: FollowNetwork, charging: Boolean) {
        val job =
            job(id, network, charging, batteryNotLow = false, runExtras(trigger))
                .setPeriodic(PERIODIC_EVERY.toMillis(), FLEX.toMillis())
                .build()
        val standing = scheduler.getPendingJob(id)
        if (standing != null && standing.requiredNetwork == job.requiredNetwork) return
        scheduler.queue(job)
    }

    fun followUp(run: FollowUp, trigger: RunTrigger) {
        JobIds.followUp(run).queue(scheduler, Instant.now().plus(run.delay)) { id, extras ->
            extras.putAll(runExtras(trigger, run.failures))
            job(id, run.network, run.charging, run.batteryNotLow, extras)
                .setMinimumLatency(run.delay.toMillis())
                .heldLittle(run.charging)
                .build()
        }
    }

    fun soon() {
        if (!soon(expedited = true)) soon(expedited = false)
    }

    // Out of the expedited quota, Android refuses the job rather than running it as a regular one.
    private fun soon(expedited: Boolean): Boolean =
        JobIds.SOON.queue(scheduler, Instant.now()) { id, extras ->
            extras.putAll(runExtras(RunTrigger.Soon))
            job(id, FollowNetwork.Connected, charging = false, batteryNotLow = false, extras)
                .apply { if (expedited) setExpedited(true) else heldLittle(charging = false) }
                .build()
        }

    private fun job(
        id: Int,
        network: FollowNetwork,
        charging: Boolean,
        batteryNotLow: Boolean,
        extras: PersistableBundle,
    ): JobInfo.Builder =
        JobInfo
            .Builder(id, ComponentName(context, WorkJobService::class.java))
            .setRequiredNetworkType(
                when (network) {
                    FollowNetwork.None -> JobInfo.NETWORK_TYPE_NONE
                    FollowNetwork.Connected -> JobInfo.NETWORK_TYPE_ANY
                    FollowNetwork.Unmetered -> JobInfo.NETWORK_TYPE_UNMETERED
                },
            ).apply {
                // An expedited job may not name these at all.
                if (charging) setRequiresCharging(true)
                if (batteryNotLow) setRequiresBatteryNotLow(true)
            }.setPersisted(true)
            .setExtras(extras)

    private companion object {
        val FLEX: Duration = Duration.ofHours(2)
    }
}

// Builds up to 0.9.4 ran under WorkManager. Its jobs name a service that is gone.
private fun clearWorkManager(context: Context, scheduler: JobScheduler) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        scheduler.forNamespace("androidx.work.systemjobscheduler").cancelAll()
    } else {
        scheduler.allPendingJobs
            .filter { it.service.className.startsWith("androidx.work.") }
            .forEach { scheduler.cancel(it.id) }
    }
    context.noBackupFilesDir
        .listFiles { file -> file.name.startsWith("androidx.work.workdb") }
        ?.forEach { it.delete() }
}

internal fun JobScheduler.queue(job: JobInfo) {
    if (schedule(job) != JobScheduler.RESULT_SUCCESS) {
        EngineLog.warn("${JobIds.nameOf(job.id)} job not queued")
    }
}

/**
 * Android's flexible scheduling (14 and later, where the phone turns it on) also holds a job for a
 * charger, an idle phone or Wi-Fi it never asked for, half a day at the default priority. A high one
 * waits about half as long. On the charger most of those hold anyway.
 */
internal fun JobInfo.Builder.heldLittle(charging: Boolean): JobInfo.Builder =
    apply {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            setPriority(if (charging) JobInfo.PRIORITY_DEFAULT else JobInfo.PRIORITY_HIGH)
        }
    }

private const val TRIGGER = "trigger"
private const val FAILURES = "failures"

private fun runExtras(trigger: RunTrigger, failures: Int = 0) =
    PersistableBundle().apply {
        putString(TRIGGER, trigger.dbValue)
        putInt(FAILURES, failures)
    }

/**
 * The runs [Schedule] queues. While another run holds a lane and the app is closed, it waits for that
 * run, as the app's cancelled run is still finishing its file; still waiting after
 * [Pipeline.AWAIT_LIMIT], it ends as [RunOutcome.Busy] and comes back later.
 */
class WorkJobService : PipelineJobService() {
    override fun runOf(params: JobParameters): JobRun {
        val trigger = params.extras.getString(TRIGGER)
        return JobRun(
            RunTrigger.entries.firstOrNull { it.dbValue == trigger } ?: RunTrigger.Now,
            JOB_PASS,
            Pipeline.Turn.Await,
            only = if (params.jobId in JobIds.SOON.ids) setOf(Lane.Sync) else Lane.entries.toSet(),
            failures = params.extras.getInt(FAILURES),
        )
    }
}

// Doze may run it late, so the engine also resumes an expired pause when it opens.
class ResumeJobService : EngineJobService() {
    override suspend fun run(params: JobParameters): Boolean {
        applicationContext.startedEngine().settings.resume()
        return false
    }
}

/** Every job waiting and what for, for the diagnostics: from Android 14 it says why. */
internal fun waitingJobs(context: Context): List<String> {
    val scheduler = context.getSystemService(JobScheduler::class.java)
    return scheduler.allPendingJobs.sortedBy { it.id }.map { job ->
        val why =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ": ${pendingReason(scheduler.getPendingJobReason(job.id))}"
            } else {
                ""
            }
        JobIds.nameOf(job.id) + why
    }
}

private fun pendingReason(reason: Int): String =
    when (reason) {
        JobScheduler.PENDING_JOB_REASON_EXECUTING -> "running"
        JobScheduler.PENDING_JOB_REASON_APP_STANDBY -> "app standby"
        JobScheduler.PENDING_JOB_REASON_BACKGROUND_RESTRICTION -> "background restricted"
        JobScheduler.PENDING_JOB_REASON_CONSTRAINT_BATTERY_NOT_LOW -> "battery low"
        JobScheduler.PENDING_JOB_REASON_CONSTRAINT_CHARGING -> "charger"
        JobScheduler.PENDING_JOB_REASON_CONSTRAINT_CONNECTIVITY -> "network"
        JobScheduler.PENDING_JOB_REASON_CONSTRAINT_CONTENT_TRIGGER -> "a change of the phone's photos"
        JobScheduler.PENDING_JOB_REASON_CONSTRAINT_MINIMUM_LATENCY -> "its time"
        JobScheduler.PENDING_JOB_REASON_DEVICE_STATE -> "device state (Doze, heat or memory)"
        JobScheduler.PENDING_JOB_REASON_JOB_SCHEDULER_OPTIMIZATION -> "held by Android for a better moment"
        JobScheduler.PENDING_JOB_REASON_QUOTA -> "quota used up"
        JobScheduler.PENDING_JOB_REASON_USER -> "stopped by the user"
        else -> "reason $reason"
    }
