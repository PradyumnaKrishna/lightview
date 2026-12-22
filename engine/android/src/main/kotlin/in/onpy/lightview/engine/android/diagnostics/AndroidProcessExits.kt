// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.diagnostics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import `in`.onpy.lightview.engine.system.diagnostics.ExitReason
import `in`.onpy.lightview.engine.system.diagnostics.ExitTrace
import `in`.onpy.lightview.engine.system.diagnostics.ProcessExit
import `in`.onpy.lightview.engine.system.diagnostics.ProcessExits
import java.io.IOException
import java.time.Instant

internal class AndroidProcessExits(private val context: Context) : ProcessExits {
    override fun after(at: Instant): List<ProcessExit> =
        context
            .getSystemService(ActivityManager::class.java)
            .getHistoricalProcessExitReasons(null, 0, MAX_EXITS)
            .filter { it.timestamp > at.toEpochMilli() }
            .map { exit ->
                val reason = reason(exit)
                ProcessExit(
                    reason = reason,
                    at = Instant.ofEpochMilli(exit.timestamp),
                    description = exit.description,
                    trace = if (reason == ExitReason.Known.NotResponding) trace(exit) else null,
                )
            }

    private fun trace(exit: ApplicationExitInfo): String? =
        try {
            exit.traceInputStream?.use { ExitTrace.of(it.reader().readText()) }
        } catch (_: IOException) {
            null
        }

    // Android 17's memory limiter names itself in the description, under a reason of its own choosing.
    private fun reason(exit: ApplicationExitInfo) =
        if (exit.description?.contains("MemoryLimiter") == true) ExitReason.Known.MemoryLimit else reason(exit.reason)

    private fun reason(reason: Int): ExitReason =
        when (reason) {
            ApplicationExitInfo.REASON_LOW_MEMORY -> ExitReason.Known.LowMemory

            ApplicationExitInfo.REASON_CRASH -> ExitReason.Known.Crash

            ApplicationExitInfo.REASON_CRASH_NATIVE -> ExitReason.Known.NativeCrash

            ApplicationExitInfo.REASON_ANR -> ExitReason.Known.NotResponding

            ApplicationExitInfo.REASON_SIGNALED -> ExitReason.Known.Signaled

            ApplicationExitInfo.REASON_OTHER -> ExitReason.Known.Other

            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> ExitReason.Known.ExcessiveResourceUse

            ApplicationExitInfo.REASON_FREEZER -> ExitReason.Known.Frozen

            ApplicationExitInfo.REASON_USER_REQUESTED -> ExitReason.Known.StoppedByUser

            ApplicationExitInfo.REASON_USER_STOPPED -> ExitReason.Known.ForceStopped

            ApplicationExitInfo.REASON_PACKAGE_UPDATED -> ExitReason.Known.Updated

            ApplicationExitInfo.REASON_PERMISSION_CHANGE -> ExitReason.Known.PermissionChanged

            ApplicationExitInfo.REASON_EXIT_SELF -> ExitReason.Known.ExitedSelf

            // Android 17 QPR2 introduces REASON_MEMORY_LIMITER (17) without requiring the description marker.
            REASON_MEMORY_LIMITER -> ExitReason.Known.MemoryLimit

            else -> ExitReason.Unknown(reason)
        }

    private companion object {
        const val MAX_EXITS = 20
        const val REASON_MEMORY_LIMITER = 17
    }
}
