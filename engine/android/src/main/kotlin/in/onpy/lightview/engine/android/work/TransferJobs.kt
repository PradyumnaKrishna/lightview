// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.work

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import androidx.annotation.RequiresApi
import `in`.onpy.lightview.engine.android.EngineSettings
import `in`.onpy.lightview.engine.android.Reliability
import `in`.onpy.lightview.engine.android.RunTrigger
import `in`.onpy.lightview.engine.android.startedEngine
import `in`.onpy.lightview.engine.pipeline.RunOutcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.time.Instant
import java.util.concurrent.atomic.AtomicReference

/**
 * User-initiated data transfer jobs (Android 14+) are not held to standby-bucket quotas or the
 * ten-minute limit. WorkManager cannot schedule them, so this is JobScheduler directly. The job must
 * be scheduled while the app is visible.
 */
object TransferJobs {
    /** Job IDs well clear of WorkManager's, which uses JobScheduler from 0 upwards. */
    private const val JOB_ID_BASE = 0x4c560000

    /** The one job's ID. */
    internal const val JOB_ID = JOB_ID_BASE

    /** IDs of the separate preview and details jobs of builds before the pipeline. */
    internal val OLD_JOB_IDS = listOf(JOB_ID_BASE + 1, JOB_ID_BASE + 2)

    /**
     * Schedules the job on the networks [settings] allow bulk transfers on, with
     * [estimatedBytes] to transfer (the system sizes the job's time from it).
     *
     * @return false below Android 14 or when the system refuses; the caller falls back.
     */
    fun schedule(context: Context, settings: EngineSettings, estimatedBytes: Long): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return false
        val network =
            NetworkRequest
                .Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .apply {
                    if (settings.backgroundNeedsUnmetered) addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                }.build()
        val job =
            JobInfo
                .Builder(JOB_ID, ComponentName(context, TransferJobService::class.java))
                .setUserInitiated(true)
                .setRequiredNetwork(network)
                .setEstimatedNetworkBytes(estimatedBytes.coerceAtLeast(1), 0)
                .build()
        return context.getSystemService(JobScheduler::class.java).schedule(job) == JobScheduler.RESULT_SUCCESS
    }
}

/** Schedules the [TransferJobs] job; false when it cannot be one, so the caller falls back. */
fun interface UserJobs {
    fun schedule(settings: EngineSettings, estimatedBytes: Long): Boolean
}

/**
 * Runs the [TransferJobs] job: the pipeline, for up to [TRANSFER_JOB_PASS], waiting its
 * turn while another run holds it; then the job ends, its follow-up queued. A failure
 * that may pass asks the system to reschedule it.
 */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
class TransferJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = AtomicReference<Job?>()
    private val run = AtomicReference<Reliability.Run?>()
    private val notification = AtomicReference<WorkNotification?>()

    override fun onStartJob(params: JobParameters): Boolean {
        val shown = WorkNotification(this).also { notification.set(it) }
        // Detached at the end: the notification goes when the run's handle is dismissed.
        setNotification(params, shown.id, shown.build(), JOB_END_NOTIFICATION_POLICY_DETACH)
        // Started once recorded, so its own finally always finds itself in [running].
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                // Every exit calls jobFinished: a job left unfinished holds its notification
                // and blocks the next request until the system times it out.
                var reschedule = false
                try {
                    val engine = applicationContext.startedEngine()
                    val log = engine.reliability.begin(Reliability.Work.Pipeline, RunTrigger.Job, foreground = true)
                    run.set(log)
                    val outcome =
                        engine.runInBackground(Instant.now().plus(TRANSFER_JOB_PASS), log, shown, waitWhileBusy = true)
                    run.set(null)
                    reschedule = outcome == RunOutcome.Retry
                } catch (e: CancellationException) {
                    throw e // onStopJob logged it and the system reschedules
                } catch (e: Exception) {
                    failed(run.getAndSet(null), e)
                    reschedule = true
                } finally {
                    notification.getAndSet(null)?.dismiss()
                    run.set(null)
                    if (running.getAndSet(null) != null) jobFinished(params, reschedule)
                }
            }
        running.set(job)
        job.start()
        return true
    }

    /** The system stopped the job (a constraint lost, thermal pressure): it is rescheduled. */
    override fun onStopJob(params: JobParameters): Boolean {
        running.getAndSet(null)?.cancel()
        run.getAndSet(null)?.finish(Reliability.Outcome.Stopped, Reliability.stopReason(params.stopReason))
        notification.getAndSet(null)?.dismiss()
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
