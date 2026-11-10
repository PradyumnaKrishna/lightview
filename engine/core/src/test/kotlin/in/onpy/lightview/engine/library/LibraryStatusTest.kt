// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library

import kotlin.test.Test
import kotlin.test.assertEquals

class LibraryStatusTest {
    private val idle =
        StatusFacts(
            signedIn = true,
            paused = false,
            storagePaused = false,
            indexing = false,
            detailsLeft = 0,
            downloadingPreviews = false,
            previewsLeft = 0,
            thumbnailsLeft = 0,
            tilesWaiting = 0,
            budgetLeftBytes = 1_000_000,
            onCharger = true,
            chargerRequired = true,
            onWifi = true,
            mobileDataAllowed = false,
            lastCheck = null,
            nextCheck = null,
            usedTodayBytes = 0,
            needsOwner = 0,
            libraryGeneration = 0,
            choicesGeneration = 0,
        )

    private fun state(facts: StatusFacts) = LibraryStatus.of(facts).let { it.state to it.waitingFor }

    @Test
    fun `signed out and paused tell before anything work is doing`() {
        assertEquals(SyncState.SignedOut to null, state(idle.copy(signedIn = false, paused = true, previewsLeft = 5)))
        assertEquals(
            SyncState.Paused to null,
            state(idle.copy(paused = true, downloadingPreviews = true, previewsLeft = 5)),
        )
    }

    @Test
    fun `previews left say what they wait for, the limit first`() {
        val waiting = idle.copy(previewsLeft = 5, onCharger = false)

        assertEquals(SyncState.Waiting to WaitReason.Charger, state(waiting))
        assertEquals(SyncState.Waiting to WaitReason.DailyLimit, state(waiting.copy(budgetLeftBytes = 0)))
        assertEquals(
            SyncState.DownloadingPreviews to null,
            state(waiting.copy(onCharger = true, downloadingPreviews = true)),
        )
    }

    @Test
    fun `nothing left is up to date`() {
        assertEquals(SyncState.UpToDate to null, state(idle))
    }

    @Test
    fun `details are read off the charger, and only previews wait for it`() {
        assertEquals(
            SyncState.ReadingDetails to null,
            state(idle.copy(detailsLeft = 3, previewsLeft = 5, onCharger = false)),
        )
    }
}
