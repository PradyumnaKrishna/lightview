// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.work

import android.content.Context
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
import `in`.onpy.lightview.engine.android.LightViewEngine
import `in`.onpy.lightview.engine.android.Reliability
import `in`.onpy.lightview.engine.android.Walks
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * Runs one index pass over every library folder. Walking and metadata work stop before
 * WorkManager's ~10 minute execution limit ([JOB_PASS]), in the foreground too; if any
 * remains, a follow-up pass is queued under the daily pass's constraints. A walk
 * resumes where the pass before it stopped, and folders walked recently are not walked
 * again, so a follow-up's window goes to what is left.
 *
 * A pass that a source failure may have cut short (a dropped connection, a server
 * error) is retried with backoff; otherwise nothing would run until the daily pass.
 *
 * While the user has paused downloads a pass does nothing; one running when they
 * pause stops before its next file. A running pass shows a [WorkNotification].
 */
class IndexWorker(context: Context, params: WorkerParameters, private val engine: () -> LightViewEngine) :
    CoroutineWorker(context, params) {
    override suspend fun doWork(): Result =
        runPass(
            engine,
            Reliability.Work.Index,
            WorkNotification(applicationContext, WorkNotification.Part.Index),
            continueLater = { it.continueIndexing() },
        ) { engine, deadline, notification ->
            coroutineScope {
                val progress = launch { engine.status().collect { notification.show(indexProgress(it)) } }
                val requestedAt = inputData.getLong(IndexWork.REQUESTED_AT, 0L)
                engine
                    .indexAll(
                        deadline,
                        if (inputData.getBoolean(IndexWork.FRESH, false)) Walks.All else Walks.Due,
                        if (requestedAt > 0) Instant.ofEpochMilli(requestedAt) else Instant.now(),
                    ).also { progress.cancel() }
            }
        }
}

/** Unique work names and request shapes for indexing. */
internal object IndexWork {
    const val DAILY = "lightview.index.daily"
    const val ON_CHARGER = "lightview.index.charging"
    const val NOW = "lightview.index.now"
    const val CONTINUE = "lightview.index.continue"

    /** Input of passes the user asked for, which walk every folder even if it was walked recently. */
    const val FRESH = "fresh"

    /** Input: when the user asked (epoch millis); folders walked completely since are done. */
    const val REQUESTED_AT = "requestedAt"

    /**
     * Tag of those passes, as WorkManager does not show a waiting pass's input: it keeps
     * them fresh when re-queued, and lets a fresh request replace a details-only one.
     */
    private const val FRESH_TAG = "lightview.index.fresh"

    /**
     * Wait before retrying a pass a source failure cut short, doubling each time: long
     * enough for a dropped connection or a rate limit to clear, short enough that work
     * resumes within the hour.
     */
    const val RETRY_BACKOFF_MINUTES = 5L

    /**
     * Schedules the periodic passes: three times a day, and every six hours while
     * charging. They walk folders whose last walk is old enough (the scanner's
     * `freshAfter`), so new files show up a few times a day; opening the app never
     * walks. Android picks the exact time inside each flex window, and only while the
     * constraints hold.
     */
    fun schedulePeriodic(workManager: WorkManager, settings: EngineSettings, policy: ExistingPeriodicWorkPolicy) {
        val daily =
            PeriodicWorkRequestBuilder<IndexWorker>(8, TimeUnit.HOURS, 2, TimeUnit.HOURS)
                .addTag(trigger("daily"))
                .setConstraints(dailyConstraints(settings))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.MINUTES)
                .build()
        workManager.enqueueUniquePeriodicWork(DAILY, policy, daily)
        // Charging lifts Android's job quotas in every standby bucket but "restricted",
        // so time on the charger (usually overnight) is the main window for a backlog.
        val onCharger =
            PeriodicWorkRequestBuilder<IndexWorker>(6, TimeUnit.HOURS, 2, TimeUnit.HOURS)
                .addTag(trigger("charger"))
                .setConstraints(
                    Constraints
                        .Builder()
                        .setRequiredNetworkType(
                            networkType(settings),
                        ).setRequiresCharging(true)
                        .build(),
                ).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.MINUTES)
                .build()
        workManager.enqueueUniquePeriodicWork(ON_CHARGER, policy, onCharger)
    }

    /**
     * Starts a user-requested pass as soon as the network allows. It reads file
     * headers, so it honours the Wi-Fi-only setting, but not the battery condition.
     *
     * A pass already waiting is kept, unless this one walks every folder and the
     * waiting one does not: a fresh pass covers a details-only one, not the reverse.
     *
     * @param fresh walk every folder first; otherwise only folders due a walk.
     */
    fun runNow(workManager: WorkManager, settings: EngineSettings, fresh: Boolean = true) {
        val waiting = waitingNow(workManager)
        val policy =
            if (fresh && waiting != null &&
                FRESH_TAG !in waiting.tags
            ) {
                ExistingWorkPolicy.REPLACE
            } else {
                ExistingWorkPolicy.KEEP
            }
        workManager.enqueueUniqueWork(NOW, policy, nowRequest(settings, fresh))
    }

    /** Queues a follow-up pass after the current one, under the daily constraints. */
    fun continueLater(workManager: WorkManager, settings: EngineSettings) {
        workManager.enqueueUniqueWork(CONTINUE, ExistingWorkPolicy.APPEND_OR_REPLACE, continueRequest(settings))
    }

    private fun nowRequest(settings: EngineSettings, fresh: Boolean) =
        OneTimeWorkRequestBuilder<IndexWorker>()
            .addTag(trigger("now"))
            .apply { if (fresh) addTag(FRESH_TAG) }
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(networkType(settings)).build())
            .setInputData(workDataOf(FRESH to fresh, REQUESTED_AT to System.currentTimeMillis()))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, RETRY_BACKOFF_MINUTES, TimeUnit.MINUTES)
            .build()

    private fun continueRequest(settings: EngineSettings) =
        OneTimeWorkRequestBuilder<IndexWorker>()
            .addTag(trigger("continue"))
            .setConstraints(dailyConstraints(settings))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, RETRY_BACKOFF_MINUTES, TimeUnit.MINUTES)
            .build()

    /**
     * Re-queues one-time passes still waiting to run with [settings]' constraints, so a
     * stricter setting (for example Wi-Fi-only) also binds passes queued before it.
     * A running pass is left alone.
     */
    fun updateWaiting(workManager: WorkManager, settings: EngineSettings) {
        waitingNow(workManager)?.let {
            workManager.enqueueUniqueWork(NOW, ExistingWorkPolicy.REPLACE, nowRequest(settings, FRESH_TAG in it.tags))
        }
        if (isWaiting(workManager, CONTINUE)) {
            workManager.enqueueUniqueWork(CONTINUE, ExistingWorkPolicy.REPLACE, continueRequest(settings))
        }
    }

    private fun isWaiting(workManager: WorkManager, name: String) =
        workManager.getWorkInfosForUniqueWork(name).get().any { it.state == WorkInfo.State.ENQUEUED }

    /** The user-requested pass waiting to run, if any. */
    private fun waitingNow(workManager: WorkManager) =
        workManager.getWorkInfosForUniqueWork(NOW).get().firstOrNull { it.state == WorkInfo.State.ENQUEUED }

    fun dailyConstraints(settings: EngineSettings): Constraints =
        Constraints
            .Builder()
            .setRequiredNetworkType(networkType(settings))
            .setRequiresBatteryNotLow(true)
            .build()

    fun networkType(settings: EngineSettings) =
        if (settings.backgroundNeedsUnmetered) NetworkType.UNMETERED else NetworkType.CONNECTED
}
