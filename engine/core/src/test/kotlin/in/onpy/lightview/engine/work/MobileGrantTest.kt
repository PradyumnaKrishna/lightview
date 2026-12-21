// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MobileGrantTest {
    private val tapped = Instant.parse("2026-11-23T10:00:00Z")
    private val midnight = Instant.parse("2026-11-24T00:00:00Z")
    private val grant = MobileGrant(setOf(MobileData.Indexing), tapped, midnight)
    private val later = tapped.plus(Duration.ofMinutes(1))

    @Test
    fun `a grant ends once a look finds its work done, so work coming after doesn't ride it`() {
        assertEquals(grant, grant.after(listOf(StageState(StageId.Details, 5, null)), later))
        assertNull(grant.after(emptyList(), later))
    }

    @Test
    fun `a look begun before the tap leaves the grant as it is`() {
        assertEquals(grant, grant.after(emptyList(), tapped.minusMillis(1)))
    }

    @Test
    fun `a grant ends when its work waits for the daily limit or the charger`() {
        assertNull(grant.after(listOf(StageState(StageId.Details, 5, Wait.DailyLimit(midnight))), later))
        val previews = MobileGrant(setOf(MobileData.Previews), tapped, midnight)
        assertNull(previews.after(listOf(StageState(StageId.Previews, 5, Wait.Charger)), later))
    }

    @Test
    fun `a yes isn't held for a stage the pause holds`() {
        assertNull(grant.after(listOf(StageState(StageId.Details, 5, Wait.Paused(null))), later))
    }

    @Test
    fun `a grant ends at the end of its day`() {
        assertEquals(emptySet(), grant.liveAt(midnight))
        assertNull(grant.after(listOf(StageState(StageId.Details, 5, null)), midnight))
    }

    @Test
    fun `a lane's look judges only the kinds its own stages move`() {
        val both = MobileGrant(setOf(MobileData.Indexing, MobileData.Previews), tapped, midnight)

        val left = both.after(emptyList(), later, Lane.Media)

        assertEquals(setOf(MobileData.Indexing), left?.kinds)
    }
}
