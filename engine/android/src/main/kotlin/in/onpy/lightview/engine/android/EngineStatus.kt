// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import `in`.onpy.lightview.engine.library.Issues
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
    /** Files that need the user's attention, ignored ones left out (see [Issues]). */
    val problemFiles: Long,
    val unlistedFolders: Long,
    val storagePaused: Boolean,
)

data class FolderStatus(
    val id: Long,
    val kind: String,
    val displayName: String,
    /** Files in the library: present, outside the subfolders skipped on this phone. */
    val presentFiles: Long,
    /** Of [presentFiles], the videos. */
    val videos: Long,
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

    val encryption: Encryption get() = if (kind == Folders.KIND_CRYPT) Encryption.RcloneCrypt else Encryption.None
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
