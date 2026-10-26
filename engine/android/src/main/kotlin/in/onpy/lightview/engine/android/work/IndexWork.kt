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
 * Runs one index pass over every library folder. Metadata work stops before
 * WorkManager's ~10 minute execution limit; if any remains, a follow-up pass is
 * queued under the daily pass's constraints.
 */
class IndexWorker(context: Context, params: WorkerParameters, private val engine: () -> LightViewEngine) :
    CoroutineWorker(context, params) {
    override suspend fun doWork(): Result =
        try {
            val engine = withContext(Dispatchers.IO) { engine() } // the first use opens the databases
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
        workManager.enqueueUniqueWork(NOW, ExistingWorkPolicy.KEEP, nowRequest(settings))
    }

    /** Queues a follow-up pass after the current one, under the daily constraints. */
    fun continueLater(workManager: WorkManager, settings: EngineSettings) {
        workManager.enqueueUniqueWork(CONTINUE, ExistingWorkPolicy.APPEND_OR_REPLACE, continueRequest(settings))
    }

    private fun nowRequest(settings: EngineSettings) =
        OneTimeWorkRequestBuilder<IndexWorker>()
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(networkType(settings)).build())
            .build()

    private fun continueRequest(settings: EngineSettings) =
        OneTimeWorkRequestBuilder<IndexWorker>().setConstraints(dailyConstraints(settings)).build()

    /**
     * Re-queues one-time passes still waiting to run with [settings]' constraints, so a
     * stricter setting (for example Wi-Fi-only) also binds passes queued before it.
     * A running pass is left alone.
     */
    fun updateWaiting(workManager: WorkManager, settings: EngineSettings) {
        if (isWaiting(workManager, NOW)) {
            workManager.enqueueUniqueWork(NOW, ExistingWorkPolicy.REPLACE, nowRequest(settings))
        }
        if (isWaiting(workManager, CONTINUE)) {
            workManager.enqueueUniqueWork(CONTINUE, ExistingWorkPolicy.REPLACE, continueRequest(settings))
        }
    }

    private fun isWaiting(workManager: WorkManager, name: String) =
        workManager.getWorkInfosForUniqueWork(name).get().any { it.state == WorkInfo.State.ENQUEUED }

    fun dailyConstraints(settings: EngineSettings): Constraints =
        Constraints
            .Builder()
            .setRequiredNetworkType(networkType(settings))
            .setRequiresBatteryNotLow(true)
            .build()

    fun networkType(settings: EngineSettings) = if (settings.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
}
