// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.content.Context
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import `in`.onpy.lightview.engine.android.work.CopyWorker
import `in`.onpy.lightview.engine.android.work.IndexWorker
import `in`.onpy.lightview.engine.android.work.PreviewWorker
import `in`.onpy.lightview.engine.android.work.ResumeWorker
import `in`.onpy.lightview.engine.android.work.SyncWorker

/**
 * Components Android instantiates itself reach the process's one engine through here.
 *
 * @example
 *   class App : Application(), EngineHost, Configuration.Provider {
 *       override val engine by lazy { LightViewEngine.create(this) }
 *       override val workManagerConfiguration
 *           get() = Configuration.Builder().setWorkerFactory(EngineWorkerFactory { engine }).build()
 *   }
 */
interface EngineHost {
    /** The first access opens the databases, so make it off the main thread. */
    val engine: LightViewEngine
}

internal val Context.engine: LightViewEngine get() = (applicationContext as EngineHost).engine

/** @param engine called on a worker thread when a pass starts; may open the databases. */
class EngineWorkerFactory(private val engine: () -> LightViewEngine) : WorkerFactory() {
    override fun createWorker(
        appContext: Context,
        workerClassName: String,
        workerParameters: WorkerParameters,
    ): ListenableWorker? =
        when (workerClassName) {
            IndexWorker::class.java.name -> IndexWorker(appContext, workerParameters, engine)
            PreviewWorker::class.java.name -> PreviewWorker(appContext, workerParameters, engine)
            ResumeWorker::class.java.name -> ResumeWorker(appContext, workerParameters, engine)
            SyncWorker::class.java.name -> SyncWorker(appContext, workerParameters, engine)
            CopyWorker::class.java.name -> CopyWorker(appContext, workerParameters, engine)
            else -> null
        }
}
