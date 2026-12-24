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
import `in`.onpy.lightview.engine.android.diagnostics.RunTrigger
import `in`.onpy.lightview.engine.work.Pipeline
import java.time.Duration

/**
 * Transfers the user started, scheduled while the app is visible. On Android 14 and later they are
 * user-initiated jobs, held to no standby-bucket quota and no ten-minute limit; before it, or when the
 * system refuses one, expedited jobs.
 */
internal object TransferJobs {
    /** The user's own run of every lane is under way in this process. */
    @Volatile var running = false

    /** [estimatedBytes] is what is left to download, null when not known. */
    fun schedule(
        context: Context,
        id: Int,
        service: Class<out JobService>,
        unmetered: Boolean,
        estimatedBytes: Long?,
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return false
        val info =
            builder(context, id, service, unmetered)
                .setUserInitiated(true)
                .apply { estimatedBytes?.let { setEstimatedNetworkBytes(it.coerceAtLeast(1), 0) } }
                .build()
        return context.getSystemService(JobScheduler::class.java).schedule(info) == JobScheduler.RESULT_SUCCESS
    }

    /** A regular job when Android refuses an expedited one, as it does once their quota is used up. */
    fun scheduleExpedited(context: Context, id: Int, service: Class<out JobService>) {
        val scheduler = context.getSystemService(JobScheduler::class.java)
        val expedited = builder(context, id, service, unmetered = false).setExpedited(true).build()
        if (scheduler.schedule(expedited) == JobScheduler.RESULT_SUCCESS) return
        scheduler.queue(builder(context, id, service, unmetered = false).heldLittle(charging = false).build())
    }

    private fun builder(context: Context, id: Int, service: Class<out JobService>, unmetered: Boolean) =
        JobInfo
            .Builder(id, ComponentName(context, service))
            .setRequiredNetwork(
                NetworkRequest
                    .Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    // The builder refuses a VPN by default: behind one, such as Tailscale, the job would never start.
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    .apply { if (unmetered) addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) }
                    .build(),
            )
}

class TransferJobService : PipelineJobService() {
    override fun runOf(params: JobParameters) =
        JobRun(RunTrigger.Job, TRANSFER_JOB_PASS, Pipeline.Turn.Take, userStarted = true)

    override fun starting(params: JobParameters) {
        TransferJobs.running = true
        super.starting(params)
    }

    override fun ending(params: JobParameters) {
        TransferJobs.running = false
        super.ending(params)
    }
}

// Android lets a user-initiated job run at least six hours.
private val TRANSFER_JOB_PASS: Duration = Duration.ofHours(5)
