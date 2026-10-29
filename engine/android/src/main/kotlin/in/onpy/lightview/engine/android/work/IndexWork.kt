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
import androidx.work.workDataOf
import `in`.onpy.lightview.engine.android.EngineSettings
import `in`.onpy.lightview.engine.android.EngineStatus
import `in`.onpy.lightview.engine.android.LightViewEngine
import `in`.onpy.lightview.engine.scan.ScanStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.NumberFormat
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

/**
 * Runs one index pass over every library folder. Metadata work stops before
 * WorkManager's ~10 minute execution limit; if any remains, a follow-up pass is
 * queued under the daily pass's constraints. Follow-ups skip listing the folders,
 * which the pass before them just did, so their whole window goes to metadata.
 *
 * A pass that a source failure may have cut short (a dropped connection, a server
 * error) is retried with backoff; otherwise nothing would run until the daily pass.
 *
 * While the user has paused downloads a pass does nothing; one running when they
 * pause stops before its next file. A running pass shows a [WorkNotification].
 */
class IndexWorker(context: Context, params: WorkerParameters, private val engine: () -> LightViewEngine) :
    CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val notification = WorkNotification(applicationContext, WorkNotification.INDEX, "Indexing your library")
        return try {
            val engine = withContext(Dispatchers.IO) { engine() } // the first use opens the databases
            if (engine.downloadsPaused()) return Result.success()
            val result =
                coroutineScope {
                    val progress = launch { engine.status().collect { notification.show(progress(it)) } }
                    engine
                        .indexAll(
                            deadline = Instant.now().plus(PASS_DURATION),
                            listFolders = !inputData.getBoolean(IndexWork.FOLLOW_UP, false),
                        ).also { progress.cancel() }
                }
            when {
                result.moreWork -> {
                    engine.continueIndexing()
                    Result.success()
                }

                result.sourceFailed -> {
                    Result.retry()
                }

                // Every other outcome (lost access, unreadable files, a spent budget) is
                // recorded in the catalog and shown to the user, so the pass succeeded.
                else -> {
                    Result.success()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Unexpected: retry with the configured exponential backoff.
            Log.e(TAG, "Index pass failed", e)
            Result.retry()
        } finally {
            notification.dismiss()
        }
    }

    /** Listing, then reading metadata, then local work (places, thumbnails). */
    private fun progress(status: EngineStatus): String {
        val numbers = NumberFormat.getIntegerInstance()
        val listing = status.folders.mapNotNull { it.lastScan }.filter { it.status == ScanStatus.Running }
        val pending = status.folders.sumOf { it.pendingMetadata }
        return when {
            listing.isNotEmpty() -> "Checking for new files · ${numbers.format(listing.sumOf { it.seen })} listed"
            pending > 0 -> "Reading photo details · ${numbers.format(pending)} left"
            else -> "Preparing thumbnails"
        }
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

    /** Input of follow-up passes, which skip listing the folders. */
    const val FOLLOW_UP = "followUp"

    /**
     * Wait before retrying a pass a source failure cut short, doubling each time: long
     * enough for a dropped connection or a rate limit to clear, short enough that work
     * resumes within the hour.
     */
    const val RETRY_BACKOFF_MINUTES = 5L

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
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, RETRY_BACKOFF_MINUTES, TimeUnit.MINUTES)
            .build()

    private fun continueRequest(settings: EngineSettings) =
        OneTimeWorkRequestBuilder<IndexWorker>()
            .setConstraints(dailyConstraints(settings))
            .setInputData(workDataOf(FOLLOW_UP to true))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, RETRY_BACKOFF_MINUTES, TimeUnit.MINUTES)
            .build()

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
