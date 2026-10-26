// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.work

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import `in`.onpy.lightview.engine.android.EngineSettings
import `in`.onpy.lightview.engine.android.LightViewEngine
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

/**
 * Runs one index pass over every library folder. Metadata work stops before
 * WorkManager's ~10 minute execution limit; if any remains, a follow-up pass is
 * queued under the daily pass's constraints.
 */
class IndexWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result =
        try {
            val engine = LightViewEngine.get(applicationContext)
            val result = engine.indexAll(deadline = Instant.now().plus(PASS_DURATION))
            if (result.moreWork) engine.continueIndexing()
            // Every expected outcome (incomplete scans, unreadable files, a spent budget) is
            // recorded in the catalog and shown to the user, so the pass succeeded.
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Unexpected: retry with the configured exponential backoff.
            Log.e(TAG, "Index pass failed", e)
            Result.retry()
        }

    private companion object {
        const val TAG = "LightViewIndex"
        val PASS_DURATION: Duration = Duration.ofMinutes(8)
    }
}

/** Unique work names and request shapes for indexing. */
internal object IndexWork {
    const val DAILY = "lightview.index.daily"
    const val NOW = "lightview.index.now"
    const val CONTINUE = "lightview.index.continue"

    /**
     * Schedules the daily pass. Android picks the exact time inside the flex window,
     * and only while the constraints hold.
     *
     * @param policy KEEP at startup so relaunching the app does not push the next run
     *   back; UPDATE when settings change so new constraints apply.
     */
    fun scheduleDaily(workManager: WorkManager, settings: EngineSettings, policy: ExistingPeriodicWorkPolicy) {
        val request =
            PeriodicWorkRequestBuilder<IndexWorker>(1, TimeUnit.DAYS, 6, TimeUnit.HOURS)
                .setConstraints(dailyConstraints(settings))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.MINUTES)
                .build()
        workManager.enqueueUniquePeriodicWork(DAILY, policy, request)
    }

    /**
     * Starts a user-requested pass as soon as the network allows. It reads file
     * headers, so it honours the Wi-Fi-only setting, but not the battery condition.
     */
    fun runNow(workManager: WorkManager, settings: EngineSettings) {
        val request =
            OneTimeWorkRequestBuilder<IndexWorker>()
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(networkType(settings)).build())
                .build()
        workManager.enqueueUniqueWork(NOW, ExistingWorkPolicy.KEEP, request)
    }

    /** Queues a follow-up pass after the current one, under the daily constraints. */
    fun continueLater(workManager: WorkManager, settings: EngineSettings) {
        val request = OneTimeWorkRequestBuilder<IndexWorker>().setConstraints(dailyConstraints(settings)).build()
        workManager.enqueueUniqueWork(CONTINUE, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    fun dailyConstraints(settings: EngineSettings): Constraints =
        Constraints
            .Builder()
            .setRequiredNetworkType(networkType(settings))
            .setRequiresBatteryNotLow(true)
            .build()

    private fun networkType(settings: EngineSettings) =
        if (settings.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
}
