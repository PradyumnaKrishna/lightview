// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.util.Log
import `in`.onpy.lightview.engine.diagnostics.LogFile

/**
 * The engine's log: each line to logcat under [TAG] and to the [LogFile] the diagnostics
 * share, once [keepIn] has named it (lines before go to logcat only). One per process, as
 * logcat is. Lines name no file, folder or device ([LogFile]).
 *
 * [debug] lines (one per Drive request) go to the file and to logcat at debug level, so a
 * slow sync can be read back without filling logcat at info.
 */
internal object EngineLog {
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

    fun debug(message: String) {
        Log.d(TAG, message)
        file?.write('D', message)
    }

    fun info(message: String) {
        Log.i(TAG, message)
        file?.write('I', message)
    }

    /** A failure: logcat gets its whole stack, the file only its classes and frames. */
    fun error(message: String, error: Throwable) {
        Log.e(TAG, message, error)
        file?.write('E', message, error)
    }
}
