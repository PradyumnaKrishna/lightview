// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkQuery
import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import app.cash.sqldelight.coroutines.mapToOne
import `in`.onpy.lightview.engine.android.work.IndexWork
import `in`.onpy.lightview.engine.android.work.PreviewWork
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.scan.ScanStatus
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.store.KeptStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import java.time.Instant
import java.time.LocalDate
import `in`.onpy.lightview.engine.catalog.db.FolderStatus as FolderStatusRow

internal class StatusFeed(
    private val database: CatalogDatabase,
    private val kept: KeptStore,
    private val settingsStore: SettingsStore,
    private val workManager: WorkManager,
    /** The earliest capture time within the user's preview scope; see [PreviewScope.since]. */
    private val previewsSince: (EngineSettings) -> Long,
    private val storagePaused: Flow<Boolean>,
) {
    fun flow(): Flow<EngineStatus> =
        combine(
            indexing(),
            settingsStore.settings.flatMapLatest { settings ->
                database.previewQueries
                    .progress(previewsSince(settings))
                    .asFlow()
                    .mapToList(Dispatchers.IO)
            },
            kept
                .masterBytes()
                .asFlow()
                .mapToOne(Dispatchers.IO),
            workManager.getWorkInfosFlow(WorkQuery.fromUniqueWorkNames(PreviewWork.PREVIEWS)),
            combine(
                database.userMirrorQueries
                    .generation()
                    .asFlow()
                    .mapToOne(Dispatchers.IO),
                database.workQueries
                    .problemCount()
                    .asFlow()
                    .mapToOne(Dispatchers.IO),
                database.walkQueries
                    .unlistedCount()
                    .asFlow()
                    .mapToOne(Dispatchers.IO),
                ::Triple,
            ),
        ) { status, previews, masterBytes, previewWork, (choicesGeneration, problems, unlisted) ->
            val bySource = previews.associateBy { it.source_id }
            status.copy(
                folders =
                    status.folders.map { folder ->
                        val p = bySource[folder.id]
                        folder.copy(
                            pendingThumbnails = p?.pending_thumbnails ?: 0,
                            pendingMasters = p?.pending_masters ?: 0,
                            tilesWaitingForMaster = p?.tiles_waiting ?: 0,
                        )
                    },
                keptMasterBytes = masterBytes,
                downloadingPreviews = previewWork.any { it.state == WorkInfo.State.RUNNING },
                choicesGeneration = choicesGeneration,
                problemFiles = problems,
                unlistedFolders = unlisted,
            )
        }.combine(storagePaused) { status, paused -> status.copy(storagePaused = paused) }

    /** The library folders now, read directly: right after a change, unlike [flow]'s once a second. Call on IO. */
    fun folders(): List<FolderStatus> {
        val progress =
            database.assetMetadataQueries
                .progress()
                .executeAsList()
                .associateBy { it.source_id }
        return database.librarySourceQueries.folderStatus().executeAsList().map { row ->
            val p = progress[row.id]
            row.toFolderStatus(pending = p?.pending ?: 0, unreadable = p?.unreadable ?: 0)
        }
    }

    private fun indexing(): Flow<EngineStatus> =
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
                .progress()
                .asFlow()
                .mapToList(Dispatchers.IO),
            settingsStore.settings,
            workManager.getWorkInfosFlow(
                WorkQuery.fromUniqueWorkNames(IndexWork.DAILY, IndexWork.ON_CHARGER, IndexWork.NOW, IndexWork.CONTINUE),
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
                        .filter { it.periodicityInfo != null }
                        .minOfOrNull { it.nextScheduleTimeMillis }
                        ?.takeIf { it != Long.MAX_VALUE }
                        ?.let(Instant::ofEpochMilli),
                settings = settings,
                downloadedTodayBytes = usage.firstOrNull { it.day == today }?.bytes ?: 0,
                keptMasterBytes = 0,
                downloadingPreviews = false,
                choicesGeneration = 0,
                problemFiles = 0,
                unlistedFolders = 0,
                storagePaused = false,
            )
        }

    private fun FolderStatusRow.toFolderStatus(pending: Long, unreadable: Long) =
        FolderStatus(
            id = id,
            kind = kind,
            displayName = display_name,
            // A Live Photo's video is folded into its still, as the timeline shows it.
            presentFiles = present - motion_clips,
            videos = videos - motion_clips,
            missingFiles = missing_now,
            pendingMetadata = pending,
            unreadableFiles = unreadable,
            pendingThumbnails = 0,
            pendingMasters = 0,
            tilesWaitingForMaster = 0,
            heldMissing = held_missing ?: 0,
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
