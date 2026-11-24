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
import `in`.onpy.lightview.engine.android.Reliability
import `in`.onpy.lightview.engine.android.RunTrigger
import `in`.onpy.lightview.engine.android.startedEngine
import `in`.onpy.lightview.engine.pipeline.Pipeline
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

    /**
     * Schedules the job on any network, or only an unmetered one when [unmetered] (none of
     * its work may use mobile data now), with [estimatedBytes] to transfer (the system sizes
     * the job's time from it).
     *
     * @return false below Android 14 or when the system refuses; the caller falls back.
     */
    fun schedule(context: Context, unmetered: Boolean, estimatedBytes: Long): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return false
        val network =
            NetworkRequest
                .Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .apply {
                    if (unmetered) addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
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

/** Schedules the [TransferJobs] job ([TransferJobs.schedule]); false when it cannot be one, so the caller falls back. */
fun interface UserJobs {
    fun schedule(unmetered: Boolean, estimatedBytes: Long): Boolean
}

/**
 * Runs the [TransferJobs] job: the pipeline, for up to [TRANSFER_JOB_PASS], waiting its
 * turn while another run holds it; then the job ends, its follow-up queued. A failure
 * that may pass asks the system to reschedule it.
 *
 * Android keeps one service instance for every start of the job, and scheduling the job
 * again while it runs stops the old start and begins a new one. Each start keeps its own
 * state ([Execution]), so the old one ending never touches the new one's.
 */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
class TransferJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The start the system has not stopped: only it calls [jobFinished]. */
    private val current = AtomicReference<Execution?>()

    /** One start of the job: its notification handle, its coroutine, and its run log once begun. */
    private class Execution(val notification: WorkNotification) {
        lateinit var job: Job
        val run = AtomicReference<Reliability.Run?>()
    }

    override fun onStartJob(params: JobParameters): Boolean {
        val execution = Execution(WorkNotification(this))
        val shown = execution.notification
        // Detached at the end: the notification goes when the run's handle is dismissed.
        setNotification(params, shown.id, shown.build(), JOB_END_NOTIFICATION_POLICY_DETACH)
        // Started once recorded, so its own finally always finds itself in [current].
        execution.job =
            scope.launch(start = CoroutineStart.LAZY) {
                // Every exit the system did not stop calls jobFinished: a job left unfinished
                // holds its notification and blocks the next request until the system times
                // it out.
                var reschedule = false
                try {
                    val engine = applicationContext.startedEngine()
                    val log = engine.reliability.begin(Reliability.Work.Pipeline, RunTrigger.Job, foreground = true)
                    execution.run.set(log)
                    val outcome =
                        // The user's job does the user's work: analysis waits for its own job (AnalysisJobs).
                        engine.runInBackground(
                            Instant.now().plus(TRANSFER_JOB_PASS),
                            log,
                            shown,
                            Pipeline.Turn.Take,
                            systemJob = false,
                        )
                    execution.run.set(null)
                    reschedule = outcome == RunOutcome.Retry
                } catch (e: CancellationException) {
                    throw e // onStopJob logged it and the system reschedules
                } catch (e: Exception) {
                    failed(execution.run.getAndSet(null), e)
                    reschedule = true
                } finally {
                    shown.dismiss()
                    execution.run.set(null)
                    if (current.compareAndSet(execution, null)) jobFinished(params, reschedule)
                }
            }
        current.set(execution)
        execution.job.start()
        return true
    }

    /**
     * The system stopped the job (a constraint lost, thermal pressure, a new start): it is
     * rescheduled. The run log is written off the main thread, where a catalog transaction
     * holding the database could otherwise stall it.
     */
    override fun onStopJob(params: JobParameters): Boolean {
        val execution = current.getAndSet(null) ?: return true
        execution.job.cancel()
        execution.notification.dismiss()
        execution.run.getAndSet(null)?.let { log ->
            val reason = Reliability.stopReason(params.stopReason)
            // Not in [scope]: onDestroy may cancel it before the write runs.
            CoroutineScope(Dispatchers.IO).launch { log.finish(Reliability.Outcome.Stopped, reason) }
        }
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
