// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import `in`.onpy.lightview.engine.ml.Memory
import `in`.onpy.lightview.engine.ml.PhoneLoad

/** Android's own reads of the phone's memory and heat. */
internal class AndroidPhoneLoad(private val context: Context) : PhoneLoad {
    override fun memory(): Memory {
        val info = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
        return Memory(info.lowMemory, info.availMem - info.threshold)
    }

    override fun hot() =
        context.getSystemService(PowerManager::class.java).currentThermalStatus >=
            PowerManager.THERMAL_STATUS_SEVERE
}

/**
 * Whether this phone can take r50, so Most accurate is offered and r50 may run under XNNPACK:
 * Android's 6 GB memory tier or above, and not a low-RAM device. On API 34+ the retail size (`advertisedMem`) decides; below it `totalMem` at
 * 4800 MiB, the Memory Limiter's own 6 GB floor.
 */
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
