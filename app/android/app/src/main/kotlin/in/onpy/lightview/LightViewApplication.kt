// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview

import android.app.Application
import android.util.Log
import `in`.onpy.lightview.engine.android.EngineHost
import `in`.onpy.lightview.engine.android.LightViewEngine
import `in`.onpy.lightview.engine.android.newAppScope
import `in`.onpy.lightview.engine.system.diagnostics.LogFile
import kotlinx.coroutines.launch

class LightViewApplication :
    Application(),
    EngineHost {
    override val appScope = newAppScope()

    /** Opens the databases on first access, so callers must be off the main thread. */
    private val opened = lazy { LightViewEngine.create(this, appScope) }
    override val engine: LightViewEngine by opened

    override fun onCreate() {
        super.onCreate()
        // Opened early so the app's first calls find it ready. A failure is the next caller's to retry and report:
        // it must not crash a process started only to run a job.
        appScope.launch {
            try {
                engine.start()
            } catch (e: Exception) {
                Log.w("LightView", "engine start failed; retried on next use\n" + LogFile.failure(e))
            }
        }
    }

    // Delivered only as UI_HIDDEN and BACKGROUND since Android 14; an engine not open has nothing to give back.
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (!opened.isInitialized()) return
        // While a job keeps the process alive, BACKGROUND doesn't come: UI_HIDDEN does.
        when {
            level >= TRIM_MEMORY_BACKGROUND -> engine.trimMemory()
            level >= TRIM_MEMORY_UI_HIDDEN -> engine.uiHidden()
        }
    }
}
