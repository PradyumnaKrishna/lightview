// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.platform

import android.util.Log
import `in`.onpy.lightview.engine.android.TAG
import `in`.onpy.lightview.engine.android.engine
import `in`.onpy.lightview.engine.common.Logger
import `in`.onpy.lightview.engine.system.diagnostics.LogFile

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
        val line = LogFile.withoutPaths(message)
        Log.i(TAG, line)
        file?.write('I', line)
    }

    override fun warn(message: String) {
        val line = LogFile.withoutPaths(message)
        Log.w(TAG, line)
        file?.write('W', line)
    }

    // Logcat, like the file, gets only classes and frames, as messages may quote names; the whole
    // stack goes to the debug lines.
    override fun error(message: String, error: Throwable) {
        val line = LogFile.withoutPaths(message)
        Log.e(TAG, line + "\n" + LogFile.failure(error))
        if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, line, error)
        file?.write('E', line, error)
    }
}
