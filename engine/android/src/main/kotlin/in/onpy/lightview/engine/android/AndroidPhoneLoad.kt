// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.app.ActivityManager
import android.content.Context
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
