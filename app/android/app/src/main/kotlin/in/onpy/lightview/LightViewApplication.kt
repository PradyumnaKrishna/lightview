// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview

import android.app.Application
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
        // Built and started off the main thread as the process starts, so the app's first
        // calls find it ready rather than opening the databases themselves.
        CoroutineScope(Dispatchers.IO).launch { engine.start() }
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
