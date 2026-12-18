// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work

import kotlin.test.Test
import kotlin.test.assertEquals

class PhoneStateTest {
    @Test
    fun `on the charger Battery Saver holds nothing back`() {
        val charging =
            PhoneState.of(
                online = true,
                metered = false,
                onCharger = true,
                batteryLow = true,
                batterySaver = true,
            )
        val unplugged =
            PhoneState.of(
                online = true,
                metered = false,
                onCharger = false,
                batteryLow = false,
                batterySaver = true,
            )

        assertEquals(Power.Charging to false, charging.power to charging.saver)
        assertEquals(Power.Low to true, unplugged.power to unplugged.saver)
    }
}
