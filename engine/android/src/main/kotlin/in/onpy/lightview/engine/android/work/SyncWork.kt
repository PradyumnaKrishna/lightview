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
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import `in`.onpy.lightview.engine.android.Copied
import `in`.onpy.lightview.engine.android.EngineSettings
import `in`.onpy.lightview.engine.android.LightViewEngine
import `in`.onpy.lightview.engine.android.MobileData
import `in`.onpy.lightview.engine.android.SyncProblem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit

/** One sync of the user's choices with the library's other devices ([LibrarySync.syncNow]). */
class SyncWorker(context: Context, params: WorkerParameters, private val engine: () -> LightViewEngine) :
    CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val status = withContext(Dispatchers.IO) { engine() }.sync.syncInBackground() ?: return Result.success()
        // Offline or rate limited passes; anything else waits for the user or the next period.
        return if ((status.problem as? SyncProblem.Unreachable)?.passes == true) Result.retry() else Result.success()
    }
}

/**
 * One run of copies of kept data with the library's other devices ([LibrarySync.copy]),
 * stopping before JobScheduler's limit ([JOB_PASS]) and queuing a follow-up for what is
 * left. Packs it brought in let the details waiting for them be read ([in.onpy.lightview.engine.android.LibrarySync.packsWaiting]).
 */
class CopyWorker(context: Context, params: WorkerParameters, private val engine: () -> LightViewEngine) :
    CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val engine = withContext(Dispatchers.IO) { engine() }
        val copied = engine.sync.copy(Instant.now().plus(JOB_PASS))
        if (copied.received > 0) engine.continueIndexing()
        return when (copied.next) {
            Copied.Next.Done -> {
                Result.success()
            }

            Copied.Next.More -> {
                CopyWork.continueLater(WorkManager.getInstance(applicationContext), engine.settings())
                Result.success()
            }

            Copied.Next.Retry -> {
                Result.retry()
            }
        }
    }
}

/**
 * The work that runs [CopyWorker]: queued by each choices sync when there are copies to
 * make, one at a time. Copies are bulk transfers, so it waits for a network background
 * downloads may use, and for the charger while Backups only while charging is on.
 */
internal object CopyWork {
    private const val COPIES = "lightview.sync.copies"

    private fun request(settings: EngineSettings) =
        OneTimeWorkRequestBuilder<CopyWorker>()
            .setConstraints(
                Constraints
                    .Builder()
                    .setRequiredNetworkType(IndexWork.networkType(settings))
                    .setRequiresCharging(settings.backupsWhileChargingOnly)
                    .build(),
            ).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, IndexWork.RETRY_BACKOFF_MINUTES, TimeUnit.MINUTES)
            .build()

    /** Queues a run, unless one is queued or running already. */
    fun request(workManager: WorkManager, settings: EngineSettings) {
        workManager.enqueueUniqueWork(COPIES, ExistingWorkPolicy.KEEP, request(settings))
    }

    /** Queues the next run, after the one running now. */
    fun continueLater(workManager: WorkManager, settings: EngineSettings) {
        workManager.enqueueUniqueWork(COPIES, ExistingWorkPolicy.APPEND_OR_REPLACE, request(settings))
    }

    /**
     * Gives a waiting run (queued, or chained behind one) the constraints of [settings]. A
     * running one goes on: it stops before its next pack once the rules no longer allow it,
     * and queues its follow-up with the settings then. WorkManager keeps the constraints a
     * run was queued with, even when it restarts an interrupted run after the process died,
     * so the engine calls this on start too (nothing runs then). Blocks; call on an IO thread.
     */
    fun reschedule(workManager: WorkManager, settings: EngineSettings) {
        val runs = workManager.getWorkInfosForUniqueWork(COPIES).get()
        val waiting = runs.any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }
        if (waiting && runs.none { it.state == WorkInfo.State.RUNNING }) {
            workManager.enqueueUniqueWork(COPIES, ExistingWorkPolicy.REPLACE, request(settings))
        }
    }

    fun cancel(workManager: WorkManager) {
        workManager.cancelUniqueWork(COPIES)
    }
}

/**
 * The jobs that run [SyncWorker]: every few hours, and soon after a change. They follow the
 * library's Mobile data setting ("Never" waits for Wi-Fi); choices are a few KB, so the
 * daily limit doesn't count them, and Pause holds them (the worker checks it). Copies of
 * kept data go in [CopyWork], which each sync queues.
 */
internal object SyncWork {
    private const val PERIODIC = "lightview.sync"
    private const val SOON = "lightview.sync.soon"

    /** Other devices' changes arrive within this; the user's own go out within [SOON_DELAY]. */
    private val EVERY: Duration = Duration.ofHours(6)
    private val SOON_DELAY: Duration = Duration.ofSeconds(30)

    private fun network(settings: EngineSettings) =
        Constraints
            .Builder()
            .setRequiredNetworkType(
                if (settings.mobileData == MobileData.Never) NetworkType.UNMETERED else NetworkType.CONNECTED,
            ).build()

    /** [policy] UPDATE at startup and after the Mobile data setting changed, so the request is current. */
    fun schedule(workManager: WorkManager, settings: EngineSettings, policy: ExistingPeriodicWorkPolicy) {
        val request = PeriodicWorkRequestBuilder<SyncWorker>(EVERY).setConstraints(network(settings)).build()
        workManager.enqueueUniquePeriodicWork(PERIODIC, policy, request)
    }

    /** A burst of changes restarts the wait, so it goes out as one batch. */
    fun soon(workManager: WorkManager, settings: EngineSettings) {
        val request =
            OneTimeWorkRequestBuilder<SyncWorker>()
                .setInitialDelay(
                    SOON_DELAY,
                ).setConstraints(network(settings))
                .build()
        workManager.enqueueUniqueWork(SOON, ExistingWorkPolicy.REPLACE, request)
    }

    fun cancel(workManager: WorkManager) {
        workManager.cancelUniqueWork(PERIODIC)
        workManager.cancelUniqueWork(SOON)
    }
}
