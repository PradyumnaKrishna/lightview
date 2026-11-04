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
import android.os.PersistableBundle
import android.util.Log
import androidx.annotation.RequiresApi
import `in`.onpy.lightview.engine.android.EngineSettings
import `in`.onpy.lightview.engine.android.LightViewEngine
import `in`.onpy.lightview.engine.android.Reliability
import `in`.onpy.lightview.engine.android.Walks
import `in`.onpy.lightview.engine.android.engine
import `in`.onpy.lightview.engine.io.LocalStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/**
 * Work the user starts with a button ("Index now", "Download previews now") as a
 * user-initiated data transfer job (Android 14+): not held to standby-bucket quotas or
 * the ten-minute limit, shown in the system's Task Manager with its notification, and
 * rescheduled by the system if it stops it. WorkManager cannot schedule these, so it
 * is JobScheduler directly. Android 12–13 fall back to expedited WorkManager work.
 *
 * The job must be scheduled while the app is visible; the engine's calls come from the
 * app's buttons, so they are.
 */
object TransferJobs {
    enum class Kind(val jobId: Int, internal val part: WorkNotification.Part) {
        Index(JOB_ID_BASE, WorkNotification.Part.Index),
        Previews(JOB_ID_BASE + 1, WorkNotification.Part.Previews),

        /** Details of files already listed, without listing: [LightViewEngine.readDetailsNow]. */
        Details(JOB_ID_BASE + 2, WorkNotification.Part.Index),
        ;

        companion object {
            fun of(jobId: Int) = entries.first { it.jobId == jobId }
        }
    }

    /**
     * Schedules [kind] as a user-initiated job on the networks [settings] allow, with
     * [estimatedBytes] to download (the system sizes the job's time from it).
     *
     * @return false below Android 14 or when the system refuses; the caller falls back.
     */
    fun schedule(context: Context, kind: Kind, settings: EngineSettings, estimatedBytes: Long): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return false
        val network =
            NetworkRequest
                .Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .apply {
                    if (settings.backgroundNeedsUnmetered) {
                        addCapability(
                            NetworkCapabilities.NET_CAPABILITY_NOT_METERED,
                        )
                    }
                }.build()
        val job =
            JobInfo
                .Builder(kind.jobId, ComponentName(context, TransferJobService::class.java))
                .setUserInitiated(true)
                .setRequiredNetwork(network)
                .setEstimatedNetworkBytes(estimatedBytes.coerceAtLeast(1), 0)
                .setExtras(PersistableBundle().apply { putLong(REQUESTED_AT, System.currentTimeMillis()) })
                .build()
        return context.getSystemService(JobScheduler::class.java).schedule(job) == JobScheduler.RESULT_SUCCESS
    }

    /** Job IDs well clear of WorkManager's, which uses JobScheduler from 0 upwards. */
    private const val JOB_ID_BASE = 0x4c560000

    /** Extra: when the user asked (epoch millis), kept when the system restarts the job. */
    internal const val REQUESTED_AT = "requestedAt"
}

/** Schedules a [TransferJobs] job; false when it cannot be one, so the caller falls back. */
fun interface UserJobs {
    fun schedule(kind: TransferJobs.Kind, settings: EngineSettings, estimatedBytes: Long): Boolean
}

/**
 * Runs a [TransferJobs] job: an index or preview pass, repeated until nothing is left,
 * the budget is spent, or the source fails; then the job ends. A source failure asks
 * the system to reschedule it.
 */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
class TransferJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = ConcurrentHashMap<Int, Job>()
    private val runs = ConcurrentHashMap<Int, Reliability.Run>()
    private val notifications = ConcurrentHashMap<Int, WorkNotification>()

    override fun onStartJob(params: JobParameters): Boolean {
        val kind = TransferJobs.Kind.of(params.jobId)
        val notification = WorkNotification(this, kind.part).also { notifications[params.jobId] = it }
        // Detached at the end: the notification is shared with other work, and goes when the last of it does.
        setNotification(params, notification.id, notification.build("Starting"), JOB_END_NOTIFICATION_POLICY_DETACH)
        // Started once recorded, so its own finally always finds itself in [running].
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                // Every exit calls jobFinished: a job left unfinished holds its notification
                // and blocks the next request until the system times it out.
                var reschedule = false
                try {
                    val engine = applicationContext.engine
                    val work =
                        if (kind ==
                            TransferJobs.Kind.Previews
                        ) {
                            Reliability.Work.Previews
                        } else {
                            Reliability.Work.Index
                        }
                    val run = engine.reliability.begin(work, "job", foreground = true)
                    runs[params.jobId] = run
                    // A restarted job keeps its first request's time, so what it walked stays walked.
                    val requestedAt =
                        Instant.ofEpochMilli(
                            params.extras.getLong(TransferJobs.REQUESTED_AT, System.currentTimeMillis()),
                        )
                    reschedule =
                        when (kind) {
                            TransferJobs.Kind.Index -> engine.indexUntilDone(notification, Walks.All, requestedAt)
                            TransferJobs.Kind.Details -> engine.indexUntilDone(notification, Walks.None, requestedAt)
                            TransferJobs.Kind.Previews -> engine.fetchMastersUntilDone(notification)
                        }
                    runs
                        .remove(
                            params.jobId,
                        )?.finish(if (reschedule) Reliability.Outcome.Waiting else Reliability.Outcome.Done)
                } catch (e: CancellationException) {
                    throw e // onStopJob logged it and the system reschedules
                } catch (e: Exception) {
                    // A full disk would fail again at once; the next scheduled pass checks for space.
                    val full = LocalStorage.fullIn(e)
                    if (full == null) Log.e("LightView", "${kind.name} job failed", e)
                    runCatching {
                        runs.remove(params.jobId)?.finish(
                            if (full != null) Reliability.Outcome.Waiting else Reliability.Outcome.Failed,
                            full?.let { "Storage full: ${it.detail}" } ?: e.toString(),
                        )
                    }
                    reschedule = full == null
                } finally {
                    notifications.remove(params.jobId)?.dismiss()
                    runs.remove(params.jobId)
                    if (running.remove(params.jobId) != null) jobFinished(params, reschedule)
                }
            }
        running[params.jobId] = job
        job.start()
        return true
    }

    /** The system stopped the job (a constraint lost, thermal pressure): it is rescheduled. */
    override fun onStopJob(params: JobParameters): Boolean {
        running.remove(params.jobId)?.cancel()
        runs.remove(params.jobId)?.finish(Reliability.Outcome.Stopped, Reliability.stopReason(params.stopReason))
        notifications.remove(params.jobId)?.dismiss()
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
