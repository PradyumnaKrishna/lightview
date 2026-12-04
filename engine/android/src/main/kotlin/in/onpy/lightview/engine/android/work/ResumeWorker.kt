// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import `in`.onpy.lightview.engine.android.LightViewEngine
import `in`.onpy.lightview.engine.android.startedEngine

// Doze may run it late, so the engine also resumes an expired pause when it opens.
class ResumeWorker(context: Context, params: WorkerParameters, private val engine: () -> LightViewEngine) :
    CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        startedEngine(engine).updateSettings { it.copy(downloadsPaused = false, pausedUntil = null) }
        return Result.success()
    }
}
