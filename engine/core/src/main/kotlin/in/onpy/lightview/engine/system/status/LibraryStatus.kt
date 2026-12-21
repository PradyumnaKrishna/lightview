// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.system.status
import `in`.onpy.lightview.engine.work.NetworkClass
import `in`.onpy.lightview.engine.work.PipelineStatus
import `in`.onpy.lightview.engine.work.StageId
import `in`.onpy.lightview.engine.work.StageState
import `in`.onpy.lightview.engine.work.Wait
import java.time.Instant

/** In priority order: the first that holds wins. */
enum class SyncState { SignedOut, Paused, StorageLow, Checking, ReadingDetails, DownloadingPreviews, Waiting, UpToDate }

enum class WaitReason { Charger, Wifi, DailyLimit }

data class StatusFacts(
    val signedIn: Boolean,
    val driveFolders: Boolean,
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
    val pipeline: PipelineStatus = PipelineStatus(running = null, stages = emptyList()),
    /** The phone's index is reading: it runs whatever the pause or Drive's waits. */
    val phoneIndexing: Boolean = false,
    val phoneDetailsLeft: Long = 0,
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
    val running: StageId? = null,
    /** Every lane's running stage; [running] is the one a single line shows. */
    val active: Set<StageId> = setOfNotNull(running),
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
            // While Drive's details wait, only the phone's are being read.
            val phoneReading = detailsWait != null && f.phoneIndexing && f.phoneDetailsLeft > 0
            // While paused the headline says what runs: work let through the pause, and the phone's index.
            // Drive's files held by the pause, or waiting while the phone reads, aren't counted as being read.
            val readable =
                if ((f.paused && f.pipeline.heldByPause(DETAILS)) || phoneReading) f.phoneDetailsLeft else f.detailsLeft
            val state =
                when {
                    !f.signedIn && f.driveFolders -> SyncState.SignedOut
                    f.paused && f.indexing && readable == 0L -> SyncState.Checking
                    f.paused && (f.pipeline.active.any { it in DETAILS } || f.phoneIndexing) -> SyncState.ReadingDetails
                    f.paused && f.downloadingPreviews -> SyncState.DownloadingPreviews
                    f.paused && f.indexing -> SyncState.Checking
                    f.paused -> SyncState.Paused
                    f.storagePaused -> SyncState.StorageLow
                    f.indexing && f.detailsLeft == 0L -> SyncState.Checking
                    f.detailsLeft > 0 && (detailsWait == null || phoneReading) -> SyncState.ReadingDetails
                    f.downloadingPreviews -> SyncState.DownloadingPreviews
                    waitingFor != null || f.previewsLeft > 0 || f.detailsLeft > 0 -> SyncState.Waiting
                    f.indexing -> SyncState.Checking
                    else -> SyncState.UpToDate
                }
            return LibraryStatus(
                state = state,
                waitingFor = waitingFor.takeIf { state == SyncState.Waiting },
                detailsLeft = if (state == SyncState.ReadingDetails) readable else f.detailsLeft,
                previewsLeft = f.previewsLeft,
                thumbnailsLeft = f.thumbnailsLeft,
                tilesWaiting = f.tilesWaiting,
                lastCheck = f.lastCheck,
                nextCheck = f.nextCheck,
                usedTodayBytes = f.usedTodayBytes,
                needsOwner = f.needsOwner,
                libraryGeneration = f.libraryGeneration,
                running = f.pipeline.running,
                active = f.pipeline.active,
                stages = f.pipeline.stages,
                network = f.network,
            )
        }

        /** A preview stage runs, fetched from the backup or made from the original. */
        internal fun downloading(pipeline: PipelineStatus): Boolean = pipeline.active.any { it in PREVIEWS }

        internal val INDEXING = setOf(StageId.Walk, StageId.Details, StageId.Derive)

        private val DETAILS = listOf(StageId.FetchDetails, StageId.Details)
        private val PREVIEWS = listOf(StageId.FetchPreviews, StageId.Previews)

        private fun PipelineStatus.heldByPause(ids: List<StageId>): Boolean =
            stages.filter { it.id in ids }.let { held -> held.isNotEmpty() && held.all { it.waiting is Wait.Paused } }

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
