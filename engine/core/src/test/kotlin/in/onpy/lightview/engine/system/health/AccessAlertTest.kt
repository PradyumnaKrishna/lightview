// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.system.health
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AccessAlertTest {
    private val now = Instant.parse("2026-11-12T06:00:00Z")
    private val fresh = now.minus(Duration.ofHours(30)).toEpochMilli()
    private val old = now.minus(Duration.ofDays(4)).toEpochMilli()

    @Test
    fun `a library checked recently needs nothing, one unchecked for days is told`() {
        assertNull(AccessAlert.of(signedIn = true, listOf("Photos" to fresh), lost = emptyList(), now))
        assertEquals(
            AccessAlert.NotChecked("Photos", Instant.ofEpochMilli(old)),
            AccessAlert.of(signedIn = true, listOf("Photos" to old), lost = emptyList(), now),
        )
    }

    @Test
    fun `signing in again comes before everything else it causes`() {
        assertEquals(
            AccessAlert.SignedOut,
            AccessAlert.of(signedIn = false, listOf("Photos" to old), lost = listOf("Photos"), now),
        )
    }
}
