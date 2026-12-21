// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PauseGrantTest {
    private val tapped = Instant.parse("2026-12-17T10:00:00Z")
    private val later = tapped.plus(Duration.ofMinutes(1))
    private val check = PauseGrant(setOf(StageId.Walk, StageId.Details), tapped, tapped.plus(PauseGrant.LASTS))

    @Test
    fun `a lane's stages leave together at its look with nothing left, and the grant moves to that look`() {
        val withPreviews = check.copy(stages = check.stages + StageId.Previews)

        assertEquals(check, check.after(listOf(StageState(StageId.Walk, 1, null)), emptySet(), later, Lane.Indexing))
        val left = withPreviews.after(emptyList(), emptySet(), later, Lane.Indexing)
        assertEquals(PauseGrant(setOf(StageId.Previews), later, check.until), left)
    }

    @Test
    fun `a look taken before the tap keeps the grant`() {
        assertEquals(check, check.after(emptyList(), emptySet(), tapped.minusMillis(1), Lane.Indexing))
    }

    @Test
    fun `a later lane's stages stay while an earlier lane's are listed, and until a look after its leaving`() {
        val both = check.copy(stages = setOf(StageId.Details, StageId.Previews))

        assertEquals(both, both.after(emptyList(), emptySet(), later, Lane.Media))
        val mediaOnly = both.after(emptyList(), emptySet(), later, Lane.Indexing)!!
        assertEquals(mediaOnly, mediaOnly.after(emptyList(), emptySet(), later.minusMillis(1), Lane.Media))
        assertNull(mediaOnly.after(emptyList(), emptySet(), later.plusMillis(1), Lane.Media))
    }

    @Test
    fun `a stage waiting for the daily limit or set aside without progress counts as done`() {
        val limited = listOf(StageState(StageId.Walk, 1, null), StageState(StageId.Details, 5, Wait.DailyLimit(later)))

        assertEquals(check, check.after(limited, emptySet(), later, Lane.Indexing))
        assertNull(check.after(limited, setOf(StageId.Walk), later, Lane.Indexing))
    }

    @Test
    fun `nothing is left past its end`() {
        assertEquals(emptySet(), check.liveAt(check.until))
        assertNull(check.after(listOf(StageState(StageId.Details, 5, null)), emptySet(), check.until, Lane.Indexing))
    }

    @Test
    fun `a new tap joins a live grant's stages and takes its own bounds`() {
        val given = PauseGrant.given(check, setOf(StageId.Previews), later)

        assertEquals(PauseGrant(check.stages + StageId.Previews, later, later.plus(PauseGrant.LASTS)), given)
        assertEquals(setOf(StageId.Previews), PauseGrant.given(check, setOf(StageId.Previews), check.until).stages)
    }
}
