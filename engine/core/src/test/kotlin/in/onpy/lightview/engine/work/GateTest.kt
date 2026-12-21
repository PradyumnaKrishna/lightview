// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work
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
            power = Power.Battery,
            storageLow = false,
            budgetLeft = 1_000_000,
            budgetResetsAt = Instant.EPOCH,
        )

    private fun rules(prefs: WorkPreferences = WorkPreferences()) = Rules.of(prefs, Asks(), Instant.EPOCH)

    private val rules = rules()

    @Test
    fun `fetching from Drive never waits for the charger, whatever Backups only while charging says`() {
        assertNull(Gate.waitFor(StageId.FetchDetails, ready, rules(WorkPreferences(backupsWhileChargingOnly = true))))
    }

    @Test
    fun `a pause holds every stage, local work too`() {
        val paused = rules.copy(paused = true)

        val waits = StageId.entries.map { Gate.waitFor(it, ready, paused) }

        assertEquals(StageId.entries.map { Wait.Paused(null) }, waits)
    }

    @Test
    fun `a granted stage runs through the pause, the rest waits`() {
        val grant = PauseGrant(setOf(StageId.Walk), Instant.EPOCH, Instant.EPOCH.plus(PauseGrant.LASTS))
        val paused = Rules.of(WorkPreferences().paused(null), Asks(pauseOnce = grant), Instant.EPOCH)

        assertNull(Gate.waitFor(StageId.Walk, ready, paused))
        assertEquals(Wait.Paused(null), Gate.waitFor(StageId.Details, ready, paused))
    }

    @Test
    fun `a low battery holds downloads, uploads, analysis and housekeeping but never listing or syncing choices`() {
        val low = ready.copy(power = Power.Low, systemJob = true)
        val listing = setOf(StageId.Keys, StageId.Choices, StageId.Derive, StageId.Walk)

        val held = StageId.entries.filter { Gate.waitFor(it, low, rules) != null }

        assertEquals(StageId.entries - listing, held)
    }

    @Test
    fun `with Battery Saver on, what a low battery holds waits for Battery Saver`() {
        val saver = ready.copy(power = Power.Low, saver = true)

        assertEquals(Wait.BatterySaver, Gate.waitFor(StageId.Previews, saver, rules))
        assertNull(Gate.waitFor(StageId.Walk, saver, rules))
    }

    @Test
    fun `on a hotspot, listing runs by default while previews wait for Wi-Fi`() {
        val hotspot = ready.copy(metered = true)

        assertNull(Gate.waitFor(StageId.Walk, hotspot, rules))
        assertNull(Gate.waitFor(StageId.Choices, hotspot, rules.copy(onMobile = emptySet())))
        assertEquals(Wait.Wifi, Gate.waitFor(StageId.Previews, hotspot, rules))
    }

    @Test
    fun `fetching from Drive follows each kind's own mobile-data switch`() {
        val hotspot = ready.copy(metered = true)
        val indexing = rules.copy(onMobile = setOf(MobileData.Indexing))

        assertNull(Gate.waitFor(StageId.FetchDetails, hotspot, indexing))
        assertEquals(Wait.Wifi, Gate.waitFor(StageId.FetchPreviews, hotspot, indexing))
    }

    @Test
    fun `analysis waits for the charger while Smart features only while charging is on`() {
        val scheduled = ready.copy(systemJob = true)
        val anyTime = rules(WorkPreferences(analysisWhileChargingOnly = false))

        assertEquals(Wait.Charger, Gate.waitFor(StageId.Analysis, scheduled, rules))
        assertNull(Gate.waitFor(StageId.Analysis, scheduled.copy(power = Power.Charging), rules))
        assertNull(Gate.waitFor(StageId.Analysis, scheduled, anyTime))
    }

    @Test
    fun `housekeeping waits for the charger, as no switch hurries it`() {
        assertEquals(Wait.Charger, Gate.waitFor(StageId.Tidy, ready, rules))
        assertNull(Gate.waitFor(StageId.Tidy, ready.copy(power = Power.Charging), rules))
    }

    @Test
    fun `analysis runs only in a run the system's scheduler started`() {
        val charging = ready.copy(power = Power.Charging)

        assertEquals(Wait.SystemJob, Gate.waitFor(StageId.Analysis, charging, rules))
        assertNull(Gate.waitFor(StageId.Analysis, charging.copy(systemJob = true), rules))
        assertNull(Gate.waitFor(StageId.Previews, charging, rules))
    }
}
