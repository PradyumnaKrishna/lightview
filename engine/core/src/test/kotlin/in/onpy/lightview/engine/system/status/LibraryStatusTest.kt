// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.system.status
import `in`.onpy.lightview.engine.work.NetworkClass
import `in`.onpy.lightview.engine.work.PipelineStatus
import `in`.onpy.lightview.engine.work.StageId
import `in`.onpy.lightview.engine.work.StageState
import `in`.onpy.lightview.engine.work.Wait
import kotlin.test.Test
import kotlin.test.assertEquals

class LibraryStatusTest {
    private val idle =
        StatusFacts(
            signedIn = true,
            driveFolders = true,
            paused = false,
            storagePaused = false,
            indexing = false,
            detailsLeft = 0,
            downloadingPreviews = false,
            previewsLeft = 0,
            thumbnailsLeft = 0,
            tilesWaiting = 0,
            network = NetworkClass.Unmetered,
            lastCheck = null,
            nextCheck = null,
            usedTodayBytes = 0,
            needsOwner = 0,
            libraryGeneration = 0,
        )

    private fun state(facts: StatusFacts) = LibraryStatus.of(facts).let { it.state to it.waitingFor }

    private fun waiting(vararg stages: Pair<StageId, Wait?>) =
        PipelineStatus(running = null, stages = stages.map { (id, wait) -> StageState(id, 1, wait) })

    @Test
    fun `signed out and paused tell before what waits`() {
        assertEquals(SyncState.SignedOut to null, state(idle.copy(signedIn = false, paused = true, previewsLeft = 5)))
        assertEquals(
            SyncState.Paused to null,
            state(idle.copy(paused = true, previewsLeft = 5, pipeline = waiting(StageId.Previews to Wait.Wifi))),
        )
    }

    @Test
    fun `a granted walk during a pause shows as checking`() {
        assertEquals(SyncState.Checking to null, state(idle.copy(paused = true, indexing = true)))
    }

    @Test
    fun `previews fetched during a pause with details held read as downloading`() {
        val held = waiting(StageId.Details to Wait.Paused(null))
        val facts =
            idle.copy(paused = true, downloadingPreviews = true, previewsLeft = 5, detailsLeft = 3, pipeline = held)

        assertEquals(SyncState.DownloadingPreviews to null, state(facts))
    }

    @Test
    fun `phone details read during a pause count the phone's only`() {
        val facts =
            idle.copy(
                paused = true,
                indexing = true,
                phoneIndexing = true,
                detailsLeft = 500,
                phoneDetailsLeft = 3,
                pipeline = waiting(StageId.Details to Wait.Paused(null)),
            )

        val status = LibraryStatus.of(facts)

        assertEquals(SyncState.ReadingDetails to 3L, status.state to status.detailsLeft)
    }

    @Test
    fun `a library of only the phone's photos needs no sign-in`() {
        assertEquals(SyncState.UpToDate to null, state(idle.copy(signedIn = false, driveFolders = false)))
    }

    @Test
    fun `previews left say what the gate found they wait for`() {
        val waiting = idle.copy(previewsLeft = 5, pipeline = waiting(StageId.Previews to Wait.Charger))

        assertEquals(SyncState.Waiting to WaitReason.Charger, state(waiting))
        assertEquals(
            SyncState.DownloadingPreviews to null,
            state(waiting.copy(downloadingPreviews = true, pipeline = waiting(StageId.Previews to null))),
        )
    }

    @Test
    fun `details left wait for what fetching them from the backup waits for`() {
        val facts = idle.copy(detailsLeft = 3, pipeline = waiting(StageId.FetchDetails to Wait.Wifi))

        assertEquals(SyncState.Waiting to WaitReason.Wifi, state(facts))
    }

    @Test
    fun `previews fetched from the backup read as downloading`() {
        val fetching = PipelineStatus(running = StageId.FetchPreviews, stages = emptyList())
        val facts = idle.copy(previewsLeft = 5, downloadingPreviews = LibraryStatus.downloading(fetching))

        assertEquals(SyncState.DownloadingPreviews to null, state(facts))
    }

    @Test
    fun `while paused with nothing running, Drive's details left are still counted`() {
        val facts =
            idle.copy(
                paused = true,
                detailsLeft = 500,
                pipeline = waiting(StageId.Details to Wait.Paused(null)),
            )

        val status = LibraryStatus.of(facts)

        assertEquals(SyncState.Paused to 500L, status.state to status.detailsLeft)
    }

    @Test
    fun `nothing left is up to date`() {
        assertEquals(SyncState.UpToDate to null, state(idle))
    }

    @Test
    fun `details are read off the charger, and only previews wait for it`() {
        assertEquals(
            SyncState.ReadingDetails to null,
            state(
                idle.copy(
                    detailsLeft = 3,
                    previewsLeft = 5,
                    pipeline = waiting(StageId.Details to null, StageId.Previews to Wait.Charger),
                ),
            ),
        )
    }

    @Test
    fun `phone details read while Drive waits for Wi-Fi`() {
        val status =
            LibraryStatus.of(
                idle.copy(
                    phoneIndexing = true,
                    detailsLeft = 500,
                    phoneDetailsLeft = 3,
                    pipeline = waiting(StageId.Details to Wait.Wifi),
                ),
            )

        assertEquals(
            Triple(SyncState.ReadingDetails, 3L, null),
            Triple(status.state, status.detailsLeft, status.waitingFor),
        )
    }
}
