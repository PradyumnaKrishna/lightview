// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.work

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import androidx.annotation.RequiresApi
import `in`.onpy.lightview.engine.android.diagnostics.RunTrigger
import `in`.onpy.lightview.engine.work.Pipeline

/**
 * User-initiated data transfer jobs (Android 14+) are not held to standby-bucket quotas or the
 * ten-minute limit. WorkManager cannot schedule them, so this is JobScheduler directly. The job must
 * be scheduled while the app is visible.
 */
object TransferJobs {
    // Well clear of WorkManager's job IDs, which count from 0 upwards.
    private const val JOB_ID_BASE = 0x4c560000

    internal const val JOB_ID = JOB_ID_BASE

    private const val MODELS_JOB_ID = JOB_ID + 4

    // False below Android 14 or when the system refuses; the caller falls back.
    fun schedule(context: Context, unmetered: Boolean, estimatedBytes: Long): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            schedule(context, JOB_ID, TransferJobService::class.java, unmetered, estimatedBytes)

    fun scheduleModels(context: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            schedule(context, MODELS_JOB_ID, ModelDownloadJobService::class.java, unmetered = false, null)

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun schedule(
        context: Context,
        id: Int,
        service: Class<out JobService>,
        unmetered: Boolean,
        estimatedBytes: Long?,
    ): Boolean {
        val network =
            NetworkRequest
                .Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                // The builder refuses a VPN by default: behind one, such as Tailscale, the job would never start.
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .apply { if (unmetered) addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) }
                .build()
        val info =
            JobInfo
                .Builder(id, ComponentName(context, service))
                .setUserInitiated(true)
                .setRequiredNetwork(network)
                .apply { estimatedBytes?.let { setEstimatedNetworkBytes(it.coerceAtLeast(1), 0) } }
                .build()
        return context.getSystemService(JobScheduler::class.java).schedule(info) == JobScheduler.RESULT_SUCCESS
    }
}

fun interface UserJobs {
    fun schedule(unmetered: Boolean, estimatedBytes: Long): Boolean
}

@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
class TransferJobService :
    PipelineJobService(RunTrigger.Job, foreground = true, TRANSFER_JOB_PASS, Pipeline.Turn.Take, systemJob = false)
