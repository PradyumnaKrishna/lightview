// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.platform

import android.content.Context
import android.os.StatFs
import android.os.SystemClock
import `in`.onpy.lightview.engine.android.diagnostics.AndroidPhoneFacts
import `in`.onpy.lightview.engine.android.diagnostics.AndroidProcessExits
import `in`.onpy.lightview.engine.common.Basics
import `in`.onpy.lightview.engine.data.db.FreeSpace
import `in`.onpy.lightview.engine.data.db.LocalFiles
import `in`.onpy.lightview.engine.system.SystemPorts
import `in`.onpy.lightview.engine.system.settings.OriginalCache
import kotlinx.coroutines.Dispatchers
import java.time.Clock
import java.time.ZoneId
import kotlin.time.AbstractLongTimeSource
import kotlin.time.DurationUnit

internal fun androidBasics(clock: Clock): Basics =
    Basics(clock, ZoneId::systemDefault, ElapsedRealtime, EngineLog, Dispatchers.IO)

// Counts deep sleep, which the JVM's monotonic clock doesn't on Android.
private object ElapsedRealtime : AbstractLongTimeSource(DurationUnit.NANOSECONDS) {
    override fun read(): Long = SystemClock.elapsedRealtimeNanos()
}

internal fun androidSystem(
    context: Context,
    prefs: SettingsStore,
    build: AndroidBuild,
    originals: OriginalCache,
): SystemPorts {
    val freeSpace = FreeSpace { StatFs(context.noBackupFilesDir.path).availableBytes }
    return SystemPorts(
        files = LocalFiles(context.noBackupFilesDir),
        freeSpace = freeSpace,
        prefs = prefs,
        build = build,
        facts = AndroidPhoneFacts(context, freeSpace),
        exits = AndroidProcessExits(context),
        originals = originals,
    )
}
