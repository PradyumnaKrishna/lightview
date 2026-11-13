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
            lightOnMobile = true,
            bulkOnMobile = false,
            previewsWhileCharging = true,
            backupsWhileCharging = true,
        )

    @Test
    fun `fetching from Drive never waits for the charger, whatever Backups only while charging says`() {
        assertNull(Gate.waitFor(StageId.Fetch.needs, ready, rules))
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
}
