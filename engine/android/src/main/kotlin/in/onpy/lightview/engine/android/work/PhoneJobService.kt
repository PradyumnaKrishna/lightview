// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.work

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import `in`.onpy.lightview.engine.android.platform.EngineLog
import `in`.onpy.lightview.engine.android.startedEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Started by Android when its media store changes, so the phone's own photos are indexed with the
 * app closed. Kept only while the library has them ([PhoneWatch] schedules and cancels it). A
 * content-trigger job fires once, so each start schedules the next once it has finished (scheduling it
 * while it runs would stop it); it can't outlive a reboot, so the next start of the process schedules
 * it again. What a stopped start leaves is read at the next change or start of the process, which the
 * periodic background run brings at least every six hours.
 */
class PhoneJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val running = ConcurrentHashMap<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        // Recorded before it starts, so its own finally always finds itself.
        lateinit var job: Job
        job =
            scope.launch(start = CoroutineStart.LAZY) {
                // Kept when the engine can't start, as only it can say the job is no longer needed.
                var keep = true
                try {
                    val engine =
                        try {
                            applicationContext.startedEngine()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            EngineLog.error("phone job: engine didn't start", e)
                            null
                        }
                    engine?.phoneWatch?.let {
                        it.updateNow()
                        keep = it.wanted()
                    }
                } finally {
                    if (running.remove(params.jobId, job)) {
                        jobFinished(params, false)
                        if (keep) schedule(applicationContext)
                    }
                }
            }
        running[params.jobId] = job
        job.start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running.remove(params.jobId)?.cancel()
        // Cancelled by the app: the phone's photos left the library.
        if (params.stopReason != JobParameters.STOP_REASON_CANCELLED_BY_APP) schedule(this)
        return false
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val JOB_ID = TransferJobs.JOB_ID + 3

        /** Every external volume's, an SD card's too. */
        internal val WATCHED: List<Uri> =
            listOf(
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL),
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL),
            )

        fun cancel(context: Context) {
            context.getSystemService(JobScheduler::class.java).cancel(JOB_ID)
        }

        /**
         * Leaves a pending or running start alone: scheduling the job again would stop it, and the
         * engine starting inside that very start calls this.
         */
        fun ensureScheduled(context: Context) {
            if (context.getSystemService(JobScheduler::class.java).getPendingJob(JOB_ID) == null) schedule(context)
        }

        private fun schedule(context: Context) {
            fun trigger(uri: Uri) =
                JobInfo.TriggerContentUri(uri, JobInfo.TriggerContentUri.FLAG_NOTIFY_FOR_DESCENDANTS)
            val info =
                JobInfo
                    .Builder(JOB_ID, ComponentName(context, PhoneJobService::class.java))
                    .apply { WATCHED.forEach { addTriggerContentUri(trigger(it)) } }
                    .setTriggerContentUpdateDelay(TRIGGER_DELAY_MS)
                    .build()
            context.getSystemService(JobScheduler::class.java).schedule(info)
        }

        /** A copy of many files notifies for each; one start covers them. */
        private const val TRIGGER_DELAY_MS = 1_000L
    }
}
