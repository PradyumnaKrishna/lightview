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

/**
 * Whether the battery is low and the phone not on power, as JobScheduler's "battery not
 * low" judges it: Android's own low flag, so background work and its constraint agree.
 */
internal fun Context.isBatteryLow(): Boolean {
    val battery = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    return !isOnPower(battery) && battery?.getBooleanExtra(BatteryManager.EXTRA_BATTERY_LOW, false) == true
}
