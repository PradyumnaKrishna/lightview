// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview

import android.app.Application
import androidx.work.Configuration
import `in`.onpy.lightview.engine.android.EngineHost
import `in`.onpy.lightview.engine.android.EngineWorkerFactory
import `in`.onpy.lightview.engine.android.LightViewEngine

/** WorkManager's default initializer is removed in the manifest, so it initialises on first use with this. */
class LightViewApplication :
    Application(),
    EngineHost,
    Configuration.Provider {
    /** Opens the databases on first access, which callers make off the main thread. */
    override val engine: LightViewEngine by lazy { LightViewEngine.create(this) }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setWorkerFactory(EngineWorkerFactory { engine }).build()
}
