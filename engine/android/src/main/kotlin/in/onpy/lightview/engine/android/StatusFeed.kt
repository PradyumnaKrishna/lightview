// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import androidx.work.WorkManager
import androidx.work.WorkQuery
import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import app.cash.sqldelight.coroutines.mapToOne
import `in`.onpy.lightview.engine.android.work.Scheduler
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.db.FolderProgress
import `in`.onpy.lightview.engine.pipeline.PipelineStatus
import `in`.onpy.lightview.engine.pipeline.StageId
import `in`.onpy.lightview.engine.scan.ScanStatus
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.store.KeptStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import java.time.Instant
import java.time.LocalDate
import `in`.onpy.lightview.engine.catalog.db.FolderStatus as FolderStatusRow

internal class StatusFeed(
    private val database: CatalogDatabase,
    private val kept: KeptStore,
    private val settingsStore: SettingsStore,
    private val workManager: WorkManager,
    /** What the pipeline is doing. */
    private val pipeline: StateFlow<PipelineStatus>,
    private val previewsSince: (EngineSettings) -> Long,
    private val storagePaused: Flow<Boolean>,
) {
    fun flow(): Flow<EngineStatus> =
        combine(
            indexing(),
            settingsStore.settings.flatMapLatest { settings ->
                database.workQueries
                    .folderProgress(previewsSince(settings))
                    .asFlow()
                    .mapToList(Dispatchers.IO)
            },
            kept
                .masterBytes()
                .asFlow()
                .mapToOne(Dispatchers.IO),
            pipeline,
            combine(
                database.workQueries
                    .problemCount()
                    .asFlow()
                    .mapToOne(Dispatchers.IO),
                database.walkQueries
                    .unlistedCount()
                    .asFlow()
                    .mapToOne(Dispatchers.IO),
                ::Pair,
            ),
        ) { status, progress, masterBytes, pipeline, (problems, unlisted) ->
            val bySource = progress.associateBy { it.source_id }
            status.copy(
                folders = status.folders.map { it.with(bySource[it.id]) },
                keptMasterBytes = masterBytes,
                // A walk slice with no folder to walk only reads change feeds: a request each.
                indexing =
                    pipeline.running in INDEXING &&
                        !(pipeline.running == StageId.Walk && pipeline.runningLeft == 0),
                downloadingPreviews = pipeline.running == StageId.Previews,
                pipeline = pipeline,
                problemFiles = problems,
                unlistedFolders = unlisted,
            )
        }.combine(storagePaused) { status, paused -> status.copy(storagePaused = paused) }

    // Read directly, so current right after a change, unlike flow's once a second.
    suspend fun folders(): List<FolderStatus> {
        val progress =
            database.workQueries
                .folderProgress(previewsSince(settingsStore.settings.first()))
                .executeAsList()
                .associateBy { it.source_id }
        return database.librarySourceQueries.folderStatus().executeAsList().map {
            it.toFolderStatus().with(
                progress[it.id],
            )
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
            settingsStore.settings,
            workManager.getWorkInfosFlow(
                WorkQuery.fromUniqueWorkNames(Scheduler.PERIODIC, Scheduler.CHARGING),
            ),
        ) { folders, usage, settings, work ->
            // Read the zone now, not once per process, so "today" follows a zone change.
            val today = LocalDate.now().toString()
            EngineStatus(
                folders = folders.map { it.toFolderStatus() },
                nextDailyRunAt =
                    work
                        .filter { it.periodicityInfo != null }
                        .minOfOrNull { it.nextScheduleTimeMillis }
                        ?.takeIf { it != Long.MAX_VALUE }
                        ?.let(Instant::ofEpochMilli),
                settings = settings,
                downloadedTodayBytes = usage.firstOrNull { it.day == today }?.bytes ?: 0,
                keptMasterBytes = 0,
                indexing = false,
                downloadingPreviews = false,
                pipeline = PipelineStatus(running = null, stages = emptyList()),
                problemFiles = 0,
                unlistedFolders = 0,
                storagePaused = false,
            )
        }

    private fun FolderStatusRow.toFolderStatus() =
        FolderStatus(
            id = id,
            kind = kind,
            displayName = display_name,
            // A Live Photo's video is folded into its still, as the timeline shows it.
            presentFiles = present - motion_clips,
            videos = videos - motion_clips,
            missingFiles = missing_now,
            pendingMetadata = 0,
            unreadableFiles = 0,
            pendingThumbnails = 0,
            pendingMasters = 0,
            tilesWaitingForMaster = 0,
            heldMissing = held_missing ?: 0,
            lastScan = scanSummary(),
        )

    private fun FolderStatus.with(p: FolderProgress?) =
        copy(
            pendingMetadata = p?.pending ?: 0,
            unreadableFiles = p?.unreadable ?: 0,
            pendingThumbnails = p?.pending_thumbnails ?: 0,
            pendingMasters = p?.pending_masters ?: 0,
            tilesWaitingForMaster = p?.tiles_waiting ?: 0,
        )

    private fun FolderStatusRow.scanSummary(): ScanSummary? {
        val status = status ?: return null
        val startedAt = started_at ?: return null
        return ScanSummary(
            status = ScanStatus.fromDb(status),
            cause = cause?.let(SourceError::of),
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

    private companion object {
        val INDEXING = setOf(StageId.Walk, StageId.Details, StageId.Local)
    }
}
