// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.diagnostics

import android.app.ActivityManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import `in`.onpy.lightview.engine.data.db.FreeSpace
import `in`.onpy.lightview.engine.system.health.DeviceFacts
import `in`.onpy.lightview.engine.system.health.PhoneFacts
import `in`.onpy.lightview.engine.system.health.StandbyBucket

internal class AndroidPhoneFacts(private val context: Context, private val freeSpace: FreeSpace) : PhoneFacts {
    override fun facts(): DeviceFacts {
        val power = context.getSystemService(PowerManager::class.java)
        val bucket = context.getSystemService(UsageStatsManager::class.java).appStandbyBucket
        return DeviceFacts(
            batteryExempt = power.isIgnoringBatteryOptimizations(context.packageName),
            rationed = bucket > UsageStatsManager.STANDBY_BUCKET_FREQUENT,
            bucket =
                when (bucket) {
                    UsageStatsManager.STANDBY_BUCKET_ACTIVE -> StandbyBucket.Active
                    UsageStatsManager.STANDBY_BUCKET_WORKING_SET -> StandbyBucket.WorkingSet
                    UsageStatsManager.STANDBY_BUCKET_FREQUENT -> StandbyBucket.Frequent
                    UsageStatsManager.STANDBY_BUCKET_RARE -> StandbyBucket.Rare
                    UsageStatsManager.STANDBY_BUCKET_RESTRICTED -> StandbyBucket.Restricted
                    else -> StandbyBucket.Other
                },
            powerSave = power.isPowerSaveMode,
            backgroundRestricted = context.getSystemService(ActivityManager::class.java).isBackgroundRestricted,
            samsung = Build.MANUFACTURER.equals("samsung", ignoreCase = true),
            freeBytes = freeSpace.availableBytes(),
        )
    }
}
