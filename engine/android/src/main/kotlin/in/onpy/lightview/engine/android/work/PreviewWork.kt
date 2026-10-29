// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.work

import android.content.Context
import android.text.format.Formatter
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import `in`.onpy.lightview.engine.android.EngineSettings
import `in`.onpy.lightview.engine.android.LightViewEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

/**
 * Downloads master previews in the background, newest first, within the daily budget.
 *
 * Plain WorkManager work, not a foreground service: Android does not let constrained
 * background work start a `dataSync` foreground service, and caps that type's daily
 * time. Each pass stops before WorkManager's ~10 minute limit and queues a follow-up
 * if masters remain; a pass a source failure cut short is retried with backoff. While
 * a pass runs it shows a progress notification with a **Pause** action, removed when
 * the pass ends however it ends.
 */
class PreviewWorker(context: Context, params: WorkerParameters, private val engine: () -> LightViewEngine) :
    CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val notification = WorkNotification(applicationContext, WorkNotification.PREVIEWS, "Downloading previews")
        return try {
            val engine = withContext(Dispatchers.IO) { engine() } // the first use opens the databases
            notification.show(progress(kept = 0, bytes = 0))
            val result =
                engine.fetchMasters(deadline = Instant.now().plus(PASS_DURATION)) { kept, bytes ->
                    notification.show(progress(kept, bytes))
                }
            when {
                result.moreWork -> {
                    engine.continuePreviews()
                    Result.success()
                }

                // A dropped connection or a server error: try again rather than wait for
                // the next index pass to queue previews.
                result.sourceFailed -> {
                    Result.retry()
                }

                else -> {
                    Result.success()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Preview pass failed", e)
            Result.retry()
        } finally {
            notification.dismiss()
        }
    }

    private fun progress(kept: Int, bytes: Long) =
        "$kept previews, ${Formatter.formatShortFileSize(applicationContext, bytes)} this pass"

    private companion object {
        const val TAG = "LightViewPreviews"
        val PASS_DURATION: Duration = Duration.ofMinutes(8)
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
            .setConstraints(constraints(settings))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, IndexWork.RETRY_BACKOFF_MINUTES, TimeUnit.MINUTES)
            .build()
}
