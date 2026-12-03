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
    // Well clear of WorkManager's job IDs, which count from 0 upwards.
    private const val JOB_ID_BASE = 0x4c560000

    internal const val JOB_ID = JOB_ID_BASE

    // False below Android 14 or when the system refuses; the caller falls back.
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

fun interface UserJobs {
    fun schedule(unmetered: Boolean, estimatedBytes: Long): Boolean
}

/**
 * Runs the pipeline for up to [TRANSFER_JOB_PASS], taking its turn from a run that holds it.
 * Not a system job for the gate: away from the app, analysis waits for its own ([AnalysisJobs]).
 */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
class TransferJobService :
    PipelineJobService(RunTrigger.Job, foreground = true, TRANSFER_JOB_PASS, Pipeline.Turn.Take, systemJob = false)
