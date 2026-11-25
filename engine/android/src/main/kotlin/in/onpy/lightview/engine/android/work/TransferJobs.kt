// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.work

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import androidx.annotation.RequiresApi
import `in`.onpy.lightview.engine.android.RunTrigger
import `in`.onpy.lightview.engine.pipeline.Pipeline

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
 * Runs the [TransferJobs] job: the pipeline, for up to [TRANSFER_JOB_PASS], taking its turn
 * from a run that holds it; then the job ends, its follow-up queued. The user's job does the
 * user's work: analysis waits for its own job ([AnalysisJobs]).
 */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
class TransferJobService :
    PipelineJobService(RunTrigger.Job, foreground = true, TRANSFER_JOB_PASS, Pipeline.Turn.Take, systemJob = false)
