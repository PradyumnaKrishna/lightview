// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup.sync

import `in`.onpy.lightview.engine.MutableClock
import `in`.onpy.lightview.engine.backup.sync.space.FakeAppData
import `in`.onpy.lightview.engine.backup.sync.state.KeyIntent
import `in`.onpy.lightview.engine.data.choices.ClockTime
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class KeyReplacedTest {
    private val drive = FakeAppData()
    private val clock = MutableClock()
    private val key = recoveryKey()
    private val phone = TestSyncDevice("phone", drive, clock, key)
    private val tablet = TestSyncDevice("tablet", drive, clock, key)

    private val replaced = mutableSetOf<TestSyncDevice>()

    private fun sync(device: TestSyncDevice) {
        val report = device.keys.run()
        if (report.keyReplaced) replaced += device
        if (report.problem == null) device.choices()
    }

    @Test
    fun `a newer recovery key asked on another device is reported where it replaces the kept one`() {
        phone.turnOn()
        tablet.turnOn()
        repeat(3) { listOf(phone, tablet).forEach(::sync) }

        val changed = recoveryKey()
        phone.recovery = changed
        phone.asked += KeyIntent.ChangeKey(1, changed, ClockTime(clock.millis(), 0))
        repeat(2) { listOf(phone, tablet).forEach(::sync) }

        assertTrue(tablet.recovery.key.sameAs(changed.key))
        assertTrue(tablet in replaced)
        assertFalse(phone in replaced)
    }
}
