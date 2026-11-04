// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager

/**
 * Not [BatteryManager.isCharging], which is false once a plugged-in battery is full, so a phone
 * left on its charger at 100% would never count as charging.
 */
internal fun isOnPower(batteryChanged: Intent?): Boolean =
    (batteryChanged?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0

internal fun Context.isOnPower(): Boolean =
    isOnPower(registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)))
