// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.phone

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import `in`.onpy.lightview.engine.smart.analysis.Memory
import `in`.onpy.lightview.engine.smart.analysis.PhoneLoad

internal class AndroidPhoneLoad(private val context: Context) : PhoneLoad {
    private val power = context.getSystemService(PowerManager::class.java)

    @Volatile private var headroom = Float.NaN

    @Volatile private var headroomAt = -HEADROOM_EVERY_MS

    override fun memory(): Memory {
        val info = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
        return Memory(info.lowMemory, info.availMem - info.threshold)
    }

    // Rests before the phone throttles. Asked no more than every ten seconds, as Android answers NaN to
    // faster calls, each time for the ten seconds until the next; a phone without a forecast (NaN) falls back to the thermal status.
    override fun hot(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - headroomAt >= HEADROOM_EVERY_MS) {
            headroom = power.getThermalHeadroom(HEADROOM_FORECAST_S)
            headroomAt = now
        }
        val forecast = headroom
        return if (forecast.isNaN()) {
            power.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE
        } else {
            forecast >= HOT_HEADROOM
        }
    }

    private companion object {
        const val HOT_HEADROOM = 0.85f
        const val HEADROOM_FORECAST_S = 10
        const val HEADROOM_EVERY_MS = 10_000L
    }
}

// Android's 6 GB memory tier: on API 34+ the retail size decides; below it totalMem at 4800 MiB,
// the floor Android's memory tiers use for 6 GB.
internal fun capable(context: Context): Boolean {
    val manager = context.getSystemService(ActivityManager::class.java)
    if (manager.isLowRamDevice) return false
    val info = ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        info.advertisedMem >= SIX_GB
    } else {
        info.totalMem >= 4800L shl 20
    }
}

// Decimal, so a phone sold as 6 GB passes whichever unit it reports in.
private const val SIX_GB = 6_000_000_000L
