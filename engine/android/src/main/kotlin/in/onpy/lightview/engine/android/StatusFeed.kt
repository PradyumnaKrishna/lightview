// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkQuery
import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import `in`.onpy.lightview.engine.android.work.IndexWork
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.metadata.MediaRules
import `in`.onpy.lightview.engine.metadata.TagReader
import `in`.onpy.lightview.engine.scan.ScanStatus
import `in`.onpy.lightview.engine.source.SourceError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import java.time.Instant
import java.time.LocalDate
import `in`.onpy.lightview.engine.catalog.db.FolderStatus as FolderStatusRow

internal class StatusFeed(
    private val database: CatalogDatabase,
    private val settingsStore: SettingsStore,
    private val workManager: WorkManager,
) {
    fun flow(): Flow<EngineStatus> =
        combine(
            database.librarySourceQueries
                .folderStatus()
                .asFlow()
                .mapToList(Dispatchers.IO),
            database.downloadUsageQueries
                .recent()
                .asFlow()
                .mapToList(Dispatchers.IO),
            database.assetMetadataQueries
                .progress(TagReader.EXTRACTOR_VERSION, MediaRules.RULES_VERSION)
                .asFlow()
                .mapToList(Dispatchers.IO),
            settingsStore.settings,
            workManager.getWorkInfosFlow(
                WorkQuery.fromUniqueWorkNames(IndexWork.DAILY, IndexWork.NOW, IndexWork.CONTINUE),
            ),
        ) { folders, usage, progress, settings, work ->
            // Read the zone now, not once per process, so "today" follows a zone change.
            val today = LocalDate.now().toString()
            val progressBySource = progress.associateBy { it.source_id }
            EngineStatus(
                folders =
                    folders.map { row ->
                        val p = progressBySource[row.id]
                        row.toFolderStatus(pending = p?.pending ?: 0, unreadable = p?.unreadable ?: 0)
                    },
                indexing = work.any { it.state == WorkInfo.State.RUNNING },
                nextDailyRunAt =
                    work
                        .firstOrNull { it.periodicityInfo != null }
                        ?.nextScheduleTimeMillis
                        ?.takeIf { it != Long.MAX_VALUE }
                        ?.let(Instant::ofEpochMilli),
                settings = settings,
                downloadedTodayBytes = usage.firstOrNull { it.day == today }?.bytes ?: 0,
            )
        }

    private fun FolderStatusRow.toFolderStatus(pending: Long, unreadable: Long) =
        FolderStatus(
            id = id,
            displayName = display_name,
            presentFiles = present,
            missingFiles = missing_now,
            pendingMetadata = pending,
            unreadableFiles = unreadable,
            lastScan = scanSummary(),
        )

    private fun FolderStatusRow.scanSummary(): ScanSummary? {
        val status = status ?: return null
        val startedAt = started_at ?: return null
        return ScanSummary(
            status = ScanStatus.fromDb(status),
            cause = cause?.let(SourceError::valueOf),
            startedAt = Instant.ofEpochMilli(startedAt),
            finishedAt = finished_at?.let(Instant::ofEpochMilli),
            seen = seen ?: 0,
            added = added ?: 0,
            changed = changed ?: 0,
            moved = moved ?: 0,
            missing = missing ?: 0,
            reappeared = reappeared ?: 0,
            ignored = ignored ?: 0,
            error = error,
        )
    }
}
