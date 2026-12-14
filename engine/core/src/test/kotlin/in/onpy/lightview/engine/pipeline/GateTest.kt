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
    fun `the phone's own photos are listed signed out, offline and past the daily limit`() {
        val cut = ready.copy(signedIn = false, online = false, metered = true, budgetLeft = 0)

        assertNull(Gate.waitFor(StageId.Phone.needs, cut, rules))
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
    fun `a low battery with Battery Saver on waits for Battery Saver`() {
        val saverLow = ready.copy(batteryLow = true, batterySaver = true)

        assertEquals(Wait.BatterySaver, Gate.waitFor(StageId.Previews.needs, saverLow, rules))
    }

    @Test
    fun `Battery Saver holds analysis at any battery level and nothing else`() {
        val saver = ready.copy(batterySaver = true, onCharger = true, systemJob = true)
        val waits = StageId.entries.associateWith { Gate.waitFor(it.needs, saver, rules) }

        assertEquals(mapOf(StageId.Analysis to Wait.BatterySaver), waits.filterValues { it != null })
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
        val check = rules.copy(onMobile = setOf(DataKind.Check))

        assertNull(Gate.waitFor(StageId.FetchDetails.needs, hotspot, check))
        assertEquals(Wait.Wifi, Gate.waitFor(StageId.FetchPreviews.needs, hotspot, check))
    }

    @Test
    fun `syncing choices runs on mobile data with every switch off`() {
        val hotspot = ready.copy(metered = true)

        assertNull(Gate.waitFor(StageId.Choices.needs, hotspot, rules.copy(onMobile = emptySet())))
    }

    @Test
    fun `analysis waits for the charger while Smart features only while charging is on`() {
        val scheduled = ready.copy(systemJob = true)

        assertEquals(Wait.Charger, Gate.waitFor(StageId.Analysis.needs, scheduled, rules))
        assertNull(Gate.waitFor(StageId.Analysis.needs, scheduled.copy(onCharger = true), rules))
        assertNull(Gate.waitFor(StageId.Analysis.needs, scheduled, rules.copy(analysisWhileCharging = false)))
    }

    @Test
    fun `analysis runs only in a run the system's scheduler started`() {
        val charging = ready.copy(onCharger = true)

        assertEquals(Wait.SystemJob, Gate.waitFor(StageId.Analysis.needs, charging, rules))
        assertNull(Gate.waitFor(StageId.Analysis.needs, charging.copy(systemJob = true), rules))
        assertNull(Gate.waitFor(StageId.Previews.needs, charging, rules))
    }
}
