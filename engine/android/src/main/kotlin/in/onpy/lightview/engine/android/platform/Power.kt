// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.platform

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.PowerManager
import `in`.onpy.lightview.engine.android.engine
import `in`.onpy.lightview.engine.system.status.NetworkClass
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Not [BatteryManager.isCharging], which is false once a plugged-in battery is full, so a phone
 * left on its charger at 100% would never count as charging.
 */
internal fun isOnPower(batteryChanged: Intent?): Boolean =
    (batteryChanged?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0

internal fun Context.isOnPower(): Boolean =
    isOnPower(registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)))

// Android's own low flag, as JobScheduler's "battery not low" uses, so work and its constraint agree.
private fun isBatteryLow(batteryChanged: Intent?): Boolean =
    !isOnPower(batteryChanged) && batteryChanged?.getBooleanExtra(BatteryManager.EXTRA_BATTERY_LOW, false) == true

// Kept current by Android's callbacks, so the gate before each file reads a field.
internal class PhoneSignals(context: Context) {
    data class State(
        val online: Boolean,
        val metered: Boolean,
        val onCharger: Boolean,
        val batteryLow: Boolean,
        val batterySaver: Boolean,
    ) {
        val network: NetworkClass
            get() =
                when {
                    !online -> NetworkClass.Offline
                    metered -> NetworkClass.Metered
                    else -> NetworkClass.Unmetered
                }
    }

    private val state: MutableStateFlow<State>

    val now: StateFlow<State>

    init {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val power = context.getSystemService(PowerManager::class.java)
        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        val current = context.registerReceiver(null, filter)
        val network = connectivity.getNetworkCapabilities(connectivity.activeNetwork)
        state =
            MutableStateFlow(
                State(
                    online = network?.validated() == true,
                    metered = network?.metered() ?: true,
                    onCharger = isOnPower(current),
                    batteryLow = isBatteryLow(current),
                    batterySaver = power.isPowerSaveMode,
                ),
            )
        now = state.asStateFlow()
        context.registerReceiver(
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    state.update { it.copy(onCharger = isOnPower(intent), batteryLow = isBatteryLow(intent)) }
                }
            },
            filter,
        )
        context.registerReceiver(
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    state.update { it.copy(batterySaver = power.isPowerSaveMode) }
                }
            },
            IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
        )
        connectivity.registerDefaultNetworkCallback(
            object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                    state.update { it.copy(online = capabilities.validated(), metered = capabilities.metered()) }
                }

                override fun onLost(network: Network) {
                    state.update { it.copy(online = false) }
                }
            },
        )
    }
}

private fun NetworkCapabilities.validated() = hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)

private fun NetworkCapabilities.metered() = !hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
