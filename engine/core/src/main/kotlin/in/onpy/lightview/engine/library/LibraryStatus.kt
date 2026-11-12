// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library

import `in`.onpy.lightview.engine.pipeline.PipelineStatus
import `in`.onpy.lightview.engine.pipeline.Running
import `in`.onpy.lightview.engine.pipeline.StageState
import java.time.Instant

/** In priority order: the first that holds wins. */
enum class SyncState { SignedOut, Paused, StorageLow, Checking, ReadingDetails, DownloadingPreviews, Waiting, UpToDate }

enum class WaitReason { Charger, Wifi, DailyLimit }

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
    /** Downloads left today within the daily limit. */
    val budgetLeftBytes: Long,
    val onCharger: Boolean,
    val chargerRequired: Boolean,
    val onWifi: Boolean,
    val mobileDataAllowed: Boolean,
    val lastCheck: Instant?,
    val nextCheck: Instant?,
    val usedTodayBytes: Long,
    val needsOwner: Int,
    val libraryGeneration: Long,
    /** What the pipeline is doing: the stage running, and what each stage with work waits for. */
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
    /** The pipeline's stage running now, with how far its slice is. */
    val running: Running? = null,
    /** Every stage with work, in order, with what holds it. */
    val stages: List<StageState> = emptyList(),
) {
    companion object {
        fun of(f: StatusFacts): LibraryStatus {
            // What previews wait for, if anything: the first unmet condition, in the
            // order the user can act on them.
            // What details and previews wait for, if anything: details only for the limit or
            // Wi-Fi (reading them never waits for the charger), previews for any of the three.
            val detailsWait =
                when {
                    f.detailsLeft == 0L -> null
                    f.budgetLeftBytes <= 0 -> WaitReason.DailyLimit
                    !f.onWifi && !f.mobileDataAllowed -> WaitReason.Wifi
                    else -> null
                }
            val previewsWait =
                when {
                    f.previewsLeft == 0L -> null
                    f.budgetLeftBytes <= 0 -> WaitReason.DailyLimit
                    !f.onWifi && !f.mobileDataAllowed -> WaitReason.Wifi
                    f.chargerRequired && !f.onCharger -> WaitReason.Charger
                    else -> null
                }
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
                running = f.pipeline.running,
                stages = f.pipeline.stages,
            )
        }
    }
}
