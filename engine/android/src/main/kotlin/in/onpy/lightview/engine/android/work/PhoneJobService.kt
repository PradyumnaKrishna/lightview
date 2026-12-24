// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.work

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import `in`.onpy.lightview.engine.android.platform.EngineLog
import `in`.onpy.lightview.engine.android.startedEngine
import kotlinx.coroutines.CancellationException

/**
 * Started by Android when its media store changes, so the phone's own photos are indexed with the
 * app closed. Kept only while the library has them ([PhoneWatch] schedules and cancels it). A
 * content-trigger job fires once, so each start schedules the next once it has finished (scheduling it
 * while it runs would stop it); it can't outlive a reboot, so the next start of the process schedules
 * it again. What a stopped start leaves is read at the next change or start of the process, which the
 * periodic background run brings at least every six hours.
 */
class PhoneJobService : EngineJobService() {
    // Kept when the engine can't start, as only it can say the job is no longer needed.
    @Volatile private var keep = true

    override suspend fun run(params: JobParameters): Boolean {
        keep = true
        try {
            val watch = applicationContext.startedEngine().phoneWatch
            watch.updateNow()
            keep = watch.wanted()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            EngineLog.error("phone job failed", e)
        }
        return false
    }

    override fun released(params: JobParameters, stopped: Boolean) {
        if (keep && !stopped) schedule(applicationContext)
    }

    override fun stopped(params: JobParameters): Boolean {
        // Cancelled by the app: the phone's photos left the library.
        if (params.stopReason != JobParameters.STOP_REASON_CANCELLED_BY_APP) schedule(this)
        return false
    }

    companion object {
        /** Every external volume's, an SD card's too. */
        internal val WATCHED: List<Uri> =
            listOf(
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL),
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL),
            )

        fun cancel(context: Context) {
            context.getSystemService(JobScheduler::class.java).cancel(JobIds.PHONE)
        }

        /**
         * Leaves a pending or running start alone: scheduling the job again would stop it, and the
         * engine starting inside that very start calls this.
         */
        fun ensureScheduled(context: Context) {
            if (context.getSystemService(JobScheduler::class.java).getPendingJob(JobIds.PHONE) ==
                null
            ) {
                schedule(context)
            }
        }

        private fun schedule(context: Context) {
            fun trigger(uri: Uri) =
                JobInfo.TriggerContentUri(uri, JobInfo.TriggerContentUri.FLAG_NOTIFY_FOR_DESCENDANTS)
            val info =
                JobInfo
                    .Builder(JobIds.PHONE, ComponentName(context, PhoneJobService::class.java))
                    .apply { WATCHED.forEach { addTriggerContentUri(trigger(it)) } }
                    .setTriggerContentUpdateDelay(TRIGGER_DELAY_MS)
                    .build()
            context.getSystemService(JobScheduler::class.java).schedule(info)
        }

        /** A copy of many files notifies for each; one start covers them. */
        private const val TRIGGER_DELAY_MS = 1_000L
    }
}
