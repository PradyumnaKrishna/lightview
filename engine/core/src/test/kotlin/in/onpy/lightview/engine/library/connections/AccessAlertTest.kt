// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.connections
import `in`.onpy.lightview.engine.library.scan.FolderWalks
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AccessAlertTest {
    private val now = Instant.parse("2026-11-12T06:00:00Z")
    private val fresh = now.minus(Duration.ofHours(30))
    private val old = now.minus(Duration.ofDays(4))

    @Test
    fun `a library checked recently needs nothing, one unchecked for days is told`() {
        assertNull(AccessAlert.of(signedIn = true, listOf(FolderWalks("Photos", fresh, null)), lost = emptyList(), now))
        assertEquals(
            AccessAlert.NotChecked("Photos", old),
            AccessAlert.of(signedIn = true, listOf(FolderWalks("Photos", old, null)), lost = emptyList(), now),
        )
    }

    @Test
    fun `signing in again comes before everything else it causes`() {
        assertEquals(
            AccessAlert.SignedOut,
            AccessAlert.of(signedIn = false, listOf(FolderWalks("Photos", old, null)), lost = listOf("Photos"), now),
        )
    }

    @Test
    fun `a folder unchecked for days isn't told while paused, a sign-out still is`() {
        val walks = listOf(FolderWalks("Photos", old, null))

        assertNull(AccessAlert.of(signedIn = true, walks, lost = emptyList(), now, paused = true))
        assertEquals(
            AccessAlert.SignedOut,
            AccessAlert.of(signedIn = false, walks, lost = emptyList(), now, paused = true),
        )
    }

    @Test
    fun `a folder being walked again isn't told yet`() {
        val walking =
            FolderWalks("Photos", now.minus(Duration.ofDays(7)), walkingSince = now.minus(Duration.ofHours(1)))

        assertNull(AccessAlert.of(signedIn = true, listOf(walking), lost = emptyList(), now))
    }
}
