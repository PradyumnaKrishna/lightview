// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library

import `in`.onpy.lightview.engine.pipeline.PipelineStatus
import `in`.onpy.lightview.engine.pipeline.StageId
import `in`.onpy.lightview.engine.pipeline.StageState
import `in`.onpy.lightview.engine.pipeline.Wait
import java.time.Instant

/** In priority order: the first that holds wins. */
enum class SyncState { SignedOut, Paused, StorageLow, Checking, ReadingDetails, DownloadingPreviews, Waiting, UpToDate }

enum class WaitReason { Charger, Wifi, DailyLimit }

enum class NetworkClass {
    Unmetered,

    /** Includes hotspots and metered Wi-Fi. */
    Metered,

    Offline,
}

data class StatusFacts(
    val signedIn: Boolean,
    val paused: Boolean,
    val storagePaused: Boolean,
    val indexing: Boolean,
    val detailsLeft: Long,
    val downloadingPreviews: Boolean,
    val previewsLeft: Long,
    val thumbnailsLeft: Long,
    val tilesWaiting: Long,
    val network: NetworkClass,
    val lastCheck: Instant?,
    val nextCheck: Instant?,
    val usedTodayBytes: Long,
    val needsOwner: Int,
    val libraryGeneration: Long,
    /** Bumped whenever People's faces, people or hidden photos may have changed ([Library.peopleChanges]). */
    val peopleGeneration: Long,
    /**
     * What the pipeline is doing: the stage running, and what each stage with work waits
     * for, as the gate judged it under the user's rules and any one-off grant.
     */
    val pipeline: PipelineStatus = PipelineStatus(running = null, stages = emptyList()),
)

/** Judged once here so every screen tells the same story. */
data class LibraryStatus(
    val state: SyncState,
    val waitingFor: WaitReason?,
    val detailsLeft: Long,
    val previewsLeft: Long,
    val thumbnailsLeft: Long,
    val tilesWaiting: Long,
    val lastCheck: Instant?,
    val nextCheck: Instant?,
    val usedTodayBytes: Long,
    val needsOwner: Int,
    val libraryGeneration: Long,
    val peopleGeneration: Long,
    /** The pipeline's stage running now. */
    val running: StageId? = null,
    val stages: List<StageState> = emptyList(),
    val network: NetworkClass = NetworkClass.Unmetered,
) {
    companion object {
        fun of(f: StatusFacts): LibraryStatus {
            val detailsWait =
                f.pipeline.reasonFor(DETAILS).takeIf { f.detailsLeft > 0 }
            val previewsWait =
                f.pipeline.reasonFor(PREVIEWS).takeIf { f.previewsLeft > 0 }
            val waitingFor = detailsWait ?: previewsWait
            val state =
                when {
                    !f.signedIn -> SyncState.SignedOut
                    f.paused -> SyncState.Paused
                    f.storagePaused -> SyncState.StorageLow
                    f.indexing && f.detailsLeft == 0L -> SyncState.Checking
                    f.detailsLeft > 0 && detailsWait == null -> SyncState.ReadingDetails
                    f.downloadingPreviews -> SyncState.DownloadingPreviews
                    waitingFor != null || f.previewsLeft > 0 || f.detailsLeft > 0 -> SyncState.Waiting
                    f.indexing -> SyncState.Checking
                    else -> SyncState.UpToDate
                }
            return LibraryStatus(
                state = state,
                waitingFor = waitingFor.takeIf { state == SyncState.Waiting },
                detailsLeft = f.detailsLeft,
                previewsLeft = f.previewsLeft,
                thumbnailsLeft = f.thumbnailsLeft,
                tilesWaiting = f.tilesWaiting,
                lastCheck = f.lastCheck,
                nextCheck = f.nextCheck,
                usedTodayBytes = f.usedTodayBytes,
                needsOwner = f.needsOwner,
                libraryGeneration = f.libraryGeneration,
                peopleGeneration = f.peopleGeneration,
                running = f.pipeline.running,
                stages = f.pipeline.stages,
                network = f.network,
            )
        }

        private val DETAILS = listOf(StageId.FetchDetails, StageId.Details)
        private val PREVIEWS = listOf(StageId.FetchPreviews, StageId.Previews)

        /** Only waits the user is shown count. */
        private fun PipelineStatus.reasonFor(stages: List<StageId>): WaitReason? =
            this.stages.filter { it.id in stages }.firstNotNullOfOrNull {
                when (it.waiting) {
                    Wait.Wifi -> WaitReason.Wifi
                    Wait.Charger -> WaitReason.Charger
                    is Wait.DailyLimit -> WaitReason.DailyLimit
                    else -> null
                }
            }
    }
}
