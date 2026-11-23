// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.pipeline

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class GateTest {
    private val ready =
        Conditions(
            signedIn = true,
            online = true,
            metered = false,
            onCharger = false,
            storageLow = false,
            batteryLow = false,
            budgetLeft = 1_000_000,
            budgetResetsAt = Instant.EPOCH,
        )
    private val rules =
        Rules(
            paused = false,
            pausedUntil = null,
            onMobile = DataKind.ON_MOBILE_BY_DEFAULT,
            previewsWhileCharging = true,
            backupsWhileCharging = true,
        )

    @Test
    fun `fetching from Drive never waits for the charger, whatever Backups only while charging says`() {
        assertNull(Gate.waitFor(StageId.FetchDetails.needs, ready, rules))
    }

    @Test
    fun `a pause holds every stage, local work too`() {
        val paused = rules.copy(paused = true)

        val waits = StageId.entries.map { Gate.waitFor(it.needs, ready, paused) }

        assertEquals(StageId.entries.map { Wait.Paused(null) }, waits)
    }

    @Test
    fun `a low battery holds every stage`() {
        val low = ready.copy(batteryLow = true)

        val waits = StageId.entries.map { Gate.waitFor(it.needs, low, rules) }

        assertEquals(StageId.entries.map { Wait.BatteryLow }, waits)
    }

    @Test
    fun `on a hotspot, listing runs by default while previews wait for Wi-Fi`() {
        val hotspot = ready.copy(metered = true)

        assertNull(Gate.waitFor(StageId.Walk.needs, hotspot, rules))
        assertEquals(Wait.Wifi, Gate.waitFor(StageId.Previews.needs, hotspot, rules))
    }

    @Test
    fun `fetching from Drive follows each kind's own mobile-data switch`() {
        val hotspot = ready.copy(metered = true)
        val details = rules.copy(onMobile = setOf(DataKind.Details))

        assertNull(Gate.waitFor(StageId.FetchDetails.needs, hotspot, details))
        assertEquals(Wait.Wifi, Gate.waitFor(StageId.FetchPreviews.needs, hotspot, details))
    }

    @Test
    fun `syncing choices runs on mobile data with every switch off`() {
        val hotspot = ready.copy(metered = true)

        assertNull(Gate.waitFor(StageId.Choices.needs, hotspot, rules.copy(onMobile = emptySet())))
    }
}
