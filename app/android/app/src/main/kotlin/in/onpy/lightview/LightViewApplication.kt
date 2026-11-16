// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview

import android.app.Application
import android.util.Log
import androidx.work.Configuration
import androidx.work.ExperimentalConfigurationApi
import `in`.onpy.lightview.engine.android.EngineHost
import `in`.onpy.lightview.engine.android.EngineWorkerFactory
import `in`.onpy.lightview.engine.android.LightViewEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** WorkManager's default initializer is removed in the manifest, so it initialises on first use with this. */
class LightViewApplication :
    Application(),
    EngineHost,
    Configuration.Provider {
    /** Opens the databases on first access, which callers make off the main thread. */
    override val engine: LightViewEngine by lazy { LightViewEngine.create(this) }

    override fun onCreate() {
        super.onCreate()
        // Opened early so the app's first calls find it ready. A failure is the next caller's to retry and report:
        // it must not crash a process started only to run a worker.
        CoroutineScope(Dispatchers.IO).launch {
            try {
                engine.start()
            } catch (e: Exception) {
                Log.w("LightView", "engine start failed; retried on next use", e)
            }
        }
    }

    // Every pass runs under its JobScheduler job. The greedy scheduler would run it
    // in-process instead and cancel the job, so once the app leaves the screen the
    // process is an idle cached one: Samsung's memory manager killed it mid-pass on
    // a Samsung tablet, and with the job cancelled nothing restarted the pass.
    @OptIn(ExperimentalConfigurationApi::class)
    override val workManagerConfiguration: Configuration
        get() =
            Configuration
                .Builder()
                .setWorkerFactory(EngineWorkerFactory { engine })
                .setGreedySchedulerEnabled(false)
                .build()
}
