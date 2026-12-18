// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work

/**
 * The phone as work sees it. The platform keeps it current, so the gate before each file reads a field.
 *
 * @property saver Battery Saver is on and the phone not charging.
 */
data class PhoneState(val online: Boolean, val metered: Boolean, val power: Power, val saver: Boolean) {
    val network: NetworkClass get() = NetworkClass.of(online, metered)

    companion object {
        /** A charger outranks a low battery and Battery Saver, which slow work only on battery. */
        fun of(online: Boolean, metered: Boolean, onCharger: Boolean, batteryLow: Boolean, batterySaver: Boolean) =
            PhoneState(
                online = online,
                metered = metered,
                power =
                    when {
                        onCharger -> Power.Charging
                        batteryLow || batterySaver -> Power.Low
                        else -> Power.Battery
                    },
                saver = batterySaver && !onCharger,
            )
    }
}

enum class NetworkClass {
    Unmetered,

    /** Includes hotspots and metered Wi-Fi. */
    Metered,

    Offline,
    ;

    companion object {
        fun of(online: Boolean, metered: Boolean): NetworkClass =
            when {
                !online -> Offline
                metered -> Metered
                else -> Unmetered
            }
    }
}
