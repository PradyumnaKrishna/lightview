// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import `in`.onpy.lightview.engine.android.LightViewEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Duration

/**
 * Ends a timed pause ("for 1 hour", "until tomorrow"): resumes background downloads,
 * which queues an index pass and previews. Android may run it late (Doze); the engine
 * also resumes an expired pause when it opens.
 */
class ResumeWorker(context: Context, params: WorkerParameters, private val engine: () -> LightViewEngine) :
    CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        withContext(Dispatchers.IO) { engine() }.updateSettings { it.copy(downloadsPaused = false, pausedUntil = null) }
        return Result.success()
    }
}

/** The unique job that ends a timed pause. */
internal object ResumeWork {
    private const val NAME = "lightview.resume"

    /** Replaces any earlier timed pause's job. */
    fun schedule(workManager: WorkManager, after: Duration) {
        val request =
            OneTimeWorkRequestBuilder<ResumeWorker>()
                .setInitialDelay(
                    after.coerceAtLeast(Duration.ZERO),
                ).build()
        workManager.enqueueUniqueWork(NAME, ExistingWorkPolicy.REPLACE, request)
    }

    fun cancel(workManager: WorkManager) {
        workManager.cancelUniqueWork(NAME)
    }
}
