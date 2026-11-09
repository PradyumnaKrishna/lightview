// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import `in`.onpy.lightview.engine.android.LightViewEngine
import `in`.onpy.lightview.engine.android.SyncProblem
import `in`.onpy.lightview.engine.source.SourceError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Duration

/** One sync of the user's choices with the library's other devices ([LibrarySync]). */
class SyncWorker(context: Context, params: WorkerParameters, private val engine: () -> LightViewEngine) :
    CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val status = withContext(Dispatchers.IO) { engine() }.sync.syncNow()
        // Offline or rate limited passes; anything else waits for the user or the next period.
        val transient =
            (status.problem as? SyncProblem.Unreachable)?.error in setOf(SourceError.Offline, SourceError.RateLimited)
        return if (transient) Result.retry() else Result.success()
    }
}

/** The jobs that run [SyncWorker]: every few hours, and soon after a change. Choices are small, so any network will do. */
internal object SyncWork {
    private const val PERIODIC = "lightview.sync"
    private const val SOON = "lightview.sync.soon"

    /** Other devices' changes arrive within this; the user's own go out within [SOON_DELAY]. */
    private val EVERY: Duration = Duration.ofHours(3)
    private val SOON_DELAY: Duration = Duration.ofSeconds(30)

    private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    fun schedule(workManager: WorkManager) {
        val request = PeriodicWorkRequestBuilder<SyncWorker>(EVERY).setConstraints(online).build()
        workManager.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    /** A burst of changes restarts the wait, so it goes out as one batch. */
    fun soon(workManager: WorkManager) {
        val request = OneTimeWorkRequestBuilder<SyncWorker>().setInitialDelay(SOON_DELAY).setConstraints(online).build()
        workManager.enqueueUniqueWork(SOON, ExistingWorkPolicy.REPLACE, request)
    }

    fun cancel(workManager: WorkManager) {
        workManager.cancelUniqueWork(PERIODIC)
        workManager.cancelUniqueWork(SOON)
    }
}
