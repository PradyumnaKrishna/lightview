// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import java.time.Instant

data class EngineStatus(
    val folders: List<FolderStatus>,
    val indexing: Boolean,
    /** When the daily index is next eligible to run; null if it is not scheduled. */
    val nextDailyRunAt: Instant?,
    val settings: EngineSettings,
    val downloadedTodayBytes: Long,
)

data class FolderStatus(
    val id: Long,
    val displayName: String,
    val presentFiles: Long,
    val missingFiles: Long,
    val pendingMetadata: Long,
    val unreadableFiles: Long,
    val lastScan: ScanSummary?,
)

data class ScanSummary(
    /** One of `running`, `complete`, `incomplete`, `failed`, `interrupted`. */
    val status: String,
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
