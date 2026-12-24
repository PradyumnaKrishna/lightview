// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.system.status

import `in`.onpy.lightview.engine.data.db.ScanStatus
import `in`.onpy.lightview.engine.source.Encryption
import `in`.onpy.lightview.engine.source.FolderKind
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.system.settings.EngineSettings
import `in`.onpy.lightview.engine.work.PipelineStatus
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
    /** Ignored files are left out. */
    val problemFiles: Long,
    val unlistedFolders: Long,
    val storagePaused: Boolean,
    val pipeline: PipelineStatus,
    /** The phone's index is reading; [indexing] counts it too. */
    val phoneIndexing: Boolean = false,
)

data class FolderStatus(
    val id: Long,
    val kind: String,
    val displayName: String,
    /** Excludes skipped subfolders, and counts a Live Photo's video with its still, as the timeline does. */
    val presentFiles: Long,
    val videos: Long,
    val missingFiles: Long,
    val pendingMetadata: Long,
    val unreadableFiles: Long,
    val pendingThumbnails: Long,
    val pendingMasters: Long,
    val tilesWaitingForMaster: Long,
    val heldMissing: Long,
    val lastScan: ScanSummary?,
    /** Someone else's folder, shared with the account that reads it. */
    val shared: Boolean = false,
) {
    val encryption: Encryption get() = FolderKind.of(kind)?.encryption ?: Encryption.None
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
