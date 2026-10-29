// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.work

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import `in`.onpy.lightview.engine.android.EngineSettings
import `in`.onpy.lightview.engine.android.LightViewEngine
import `in`.onpy.lightview.engine.android.Reliability
import java.util.concurrent.TimeUnit

/**
 * Downloads master previews in the background, newest first, within the daily budget.
 *
 * WorkManager work, promoted to a foreground service only when the app is exempt
 * from battery optimisation ([promoteIfAllowed]): otherwise Android refuses it to
 * background work. Each pass stops before WorkManager's ~10 minute limit (half an
 * hour in the foreground) and queues a follow-up if masters remain; a pass a source
 * failure cut short is retried with backoff. While a pass runs it shows a progress notification with a **Pause** action, removed when
 * the pass ends however it ends.
 */
class PreviewWorker(context: Context, params: WorkerParameters, private val engine: () -> LightViewEngine) :
    CoroutineWorker(context, params) {
    override suspend fun doWork(): Result =
        runPass(
            engine,
            Reliability.Work.Previews,
            WorkNotification(applicationContext, WorkNotification.PREVIEWS, "Downloading previews"),
            continueLater = { it.continuePreviews() },
        ) { engine, deadline, notification ->
            notification.show(previewProgress(applicationContext, kept = 0, bytes = 0))
            engine.fetchMasters(
                deadline,
            ) { kept, bytes -> notification.show(previewProgress(applicationContext, kept, bytes)) }
        }
}

/** The unique work and request shape for master downloads. */
internal object PreviewWork {
    /** One name for a pass and its follow-ups, so replacing or cancelling it covers both. */
    const val PREVIEWS = "lightview.previews"

    /**
     * Queues a pass unless paused. [policy] KEEP after an index pass; REPLACE when
     * settings change, so new constraints apply to the pass and any follow-up.
     */
    fun enqueue(workManager: WorkManager, settings: EngineSettings, policy: ExistingWorkPolicy) {
        if (settings.downloadsPaused) return
        workManager.enqueueUniqueWork(PREVIEWS, policy, request(settings))
    }

    /**
     * Starts a pass now whatever the charging setting: the user asked for it. The
     * fallback below Android 14, where it cannot be a user-initiated job.
     */
    fun runNow(workManager: WorkManager, settings: EngineSettings) {
        if (settings.downloadsPaused) return
        val request =
            OneTimeWorkRequestBuilder<PreviewWorker>()
                .addTag(trigger("now"))
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(IndexWork.networkType(settings)).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, IndexWork.RETRY_BACKOFF_MINUTES, TimeUnit.MINUTES)
                .build()
        workManager.enqueueUniqueWork(PREVIEWS, ExistingWorkPolicy.REPLACE, request)
    }

    /** Queues a follow-up after the running pass. */
    fun continueLater(workManager: WorkManager, settings: EngineSettings) =
        enqueue(workManager, settings, ExistingWorkPolicy.APPEND_OR_REPLACE)

    fun cancel(workManager: WorkManager) {
        workManager.cancelUniqueWork(PREVIEWS)
    }

    /** Whether a pass is running now. Blocks; call on an IO thread. */
    fun isRunning(workManager: WorkManager) =
        workManager.getWorkInfosForUniqueWork(PREVIEWS).get().any { it.state == WorkInfo.State.RUNNING }

    fun constraints(settings: EngineSettings): Constraints =
        Constraints
            .Builder()
            .setRequiredNetworkType(IndexWork.networkType(settings))
            .setRequiresBatteryNotLow(true)
            .setRequiresCharging(settings.mastersWhileChargingOnly)
            .build()

    private fun request(settings: EngineSettings) =
        OneTimeWorkRequestBuilder<PreviewWorker>()
            .addTag(trigger("queued"))
            .setConstraints(constraints(settings))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, IndexWork.RETRY_BACKOFF_MINUTES, TimeUnit.MINUTES)
            .build()
}
