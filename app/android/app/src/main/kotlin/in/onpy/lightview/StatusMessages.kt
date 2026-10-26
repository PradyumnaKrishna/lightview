// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview

import `in`.onpy.lightview.engine.android.EngineStatus
import `in`.onpy.lightview.engine.android.FolderStatus
import `in`.onpy.lightview.engine.android.ScanSummary

// Engine status → Pigeon messages. Instants travel as epoch milliseconds.

internal fun EngineStatus.toMessage() =
    StatusMessage(
        folders = folders.map { it.toMessage() },
        indexing = indexing,
        nextDailyRunAtMillis = nextDailyRunAt?.toEpochMilli(),
        dailyBudgetBytes = settings.dailyBudgetBytes,
        wifiOnly = settings.wifiOnly,
        downloadedTodayBytes = downloadedTodayBytes,
    )

private fun FolderStatus.toMessage() =
    FolderMessage(
        id = id,
        displayName = displayName,
        presentFiles = presentFiles,
        missingFiles = missingFiles,
        lastScan = lastScan?.toMessage(),
    )

private fun ScanSummary.toMessage() =
    ScanMessage(
        status = status,
        startedAtMillis = startedAt.toEpochMilli(),
        finishedAtMillis = finishedAt?.toEpochMilli(),
        seen = seen,
        added = added,
        changed = changed,
        moved = moved,
        missing = missing,
        reappeared = reappeared,
        ignored = ignored,
        error = error,
    )
