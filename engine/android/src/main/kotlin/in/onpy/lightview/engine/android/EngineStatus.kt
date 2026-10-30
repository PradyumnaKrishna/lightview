// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import `in`.onpy.lightview.engine.scan.ScanStatus
import `in`.onpy.lightview.engine.source.SourceError
import java.time.Instant

data class EngineStatus(
    val folders: List<FolderStatus>,
    val indexing: Boolean,
    /** Null when no periodic pass is scheduled. */
    val nextDailyRunAt: Instant?,
    val settings: EngineSettings,
    val downloadedTodayBytes: Long,
    val keptMasterBytes: Long,
    val downloadingPreviews: Boolean,
    /** Changes whenever the user's marks or albums change, so pages showing them reload. */
    val choicesGeneration: Long,
    /** Files that need the user's attention, ignored ones left out (see [Problems]). */
    val problemFiles: Long,
    /** Folders the latest walk could not list (see [Problems.folders]). */
    val unlistedFolders: Long,
    val storagePaused: Boolean,
)

data class FolderStatus(
    val id: Long,
    val displayName: String,
    val presentFiles: Long,
    val missingFiles: Long,
    val pendingMetadata: Long,
    val unreadableFiles: Long,
    val pendingThumbnails: Long,
    val pendingMasters: Long,
    val tilesWaitingForMaster: Long,
    /**
     * Files a complete walk would have hidden, more than the sweep guard allows, held
     * until the user approves or discards it ([LightViewEngine.resolveHeldSweep]); 0 when none.
     */
    val heldMissing: Long,
    val lastScan: ScanSummary?,
) {
    val needsRepick: Boolean get() = lastScan?.cause == SourceError.PermissionRevoked
}

data class ScanSummary(
    val status: ScanStatus,
    val cause: SourceError?,
    val startedAt: Instant,
    val finishedAt: Instant?,
    val seen: Long,
    val added: Long,
    val changed: Long,
    val moved: Long,
    val missing: Long,
    val reappeared: Long,
    val ignored: Long,
    val error: String?,
)
