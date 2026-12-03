// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.util.Log
import `in`.onpy.lightview.engine.diagnostics.LogFile
import `in`.onpy.lightview.engine.diagnostics.Logger

// Lines name no file, folder or device. Debug lines go to logcat only, after
// `adb shell setprop log.tag.LightView DEBUG`.
internal object EngineLog : Logger {
    @Volatile private var file: LogFile? = null

    // A crash's lines are kept too, then Android's own handler runs.
    fun keepIn(log: LogFile) {
        file = log
        val android = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            log.write('E', "crashed on ${thread.name}", e)
            android?.uncaughtException(thread, e)
        }
    }

    fun text(): String = file?.text().orEmpty()

    override fun debug(message: String) {
        if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, message)
    }

    override fun info(message: String) {
        Log.i(TAG, message)
        file?.write('I', message)
    }

    override fun warn(message: String) {
        Log.w(TAG, message)
        file?.write('W', message)
    }

    // Logcat gets the whole stack; the file only classes and frames, as messages may quote names.
    override fun error(message: String, error: Throwable) {
        Log.e(TAG, message, error)
        file?.write('E', message, error)
    }
}
