// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.system.status

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import app.cash.sqldelight.coroutines.mapToOne
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.db.FolderProgress
import `in`.onpy.lightview.engine.common.Basics
import `in`.onpy.lightview.engine.common.Today
import `in`.onpy.lightview.engine.data.kept.KeptStore
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.system.settings.EngineSettings
import `in`.onpy.lightview.engine.work.PipelineStatus
import `in`.onpy.lightview.engine.work.StageId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import java.time.Instant
import `in`.onpy.lightview.engine.catalog.db.FolderStatus as FolderStatusRow

internal class StatusFeed(
    private val database: CatalogDatabase,
    private val kept: KeptStore,
    private val settings: Flow<EngineSettings>,
    private val nextPeriodicRun: Flow<Instant?>,
    private val pipeline: StateFlow<PipelineStatus>,
    private val phoneIndexing: StateFlow<Boolean>,
    private val storagePaused: Flow<Boolean>,
    private val basics: Basics,
) {
    private val today = Today(basics.clock, basics.zone)

    fun flow(): Flow<EngineStatus> =
        combine(
            indexing(),
            settings.flatMapLatest { settings ->
                database.workQueries
                    .folderProgress(settings.previewScope.since(today))
                    .asFlow()
                    .mapToList(basics.io)
            },
            kept
                .masterBytes()
                .asFlow()
                .mapToOne(basics.io),
            pipeline,
            combine(
                database.workQueries
                    .problemCount()
                    .asFlow()
                    .mapToOne(basics.io),
                database.walkQueries
                    .unlistedCount()
                    .asFlow()
                    .mapToOne(basics.io),
                ::Pair,
            ),
        ) { status, progress, masterBytes, pipeline, (problems, unlisted) ->
            val bySource = progress.associateBy { it.source_id }
            status.copy(
                folders = status.folders.map { it.with(bySource[it.id]) },
                keptMasterBytes = masterBytes,
                // A walk slice with no folder to walk only reads change feeds.
                indexing =
                    pipeline.active.any {
                        it in LibraryStatus.INDEXING &&
                            !(it == StageId.Walk && pipeline.left(it) == 0)
                    },
                downloadingPreviews = LibraryStatus.downloading(pipeline),
                pipeline = pipeline,
                problemFiles = problems,
                unlistedFolders = unlisted,
            )
        }.combine(storagePaused) { status, paused -> status.copy(storagePaused = paused) }
            .combine(phoneIndexing) { status, phone ->
                status.copy(indexing = status.indexing || phone, phoneIndexing = phone)
            }

    // Read directly, so current right after a change, unlike flow's once a second.
    suspend fun folders(): List<FolderStatus> {
        val progress =
            database.workQueries
                .folderProgress(settings.first().previewScope.since(today))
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
                .mapToList(basics.io),
            database.downloadUsageQueries
                .recent()
                .asFlow()
                .mapToList(basics.io),
            settings,
            nextPeriodicRun,
        ) { folders, usage, settings, nextRun ->
            val today = today.date().toString()
            EngineStatus(
                folders = folders.map { it.toFolderStatus() },
                nextDailyRunAt = nextRun,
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
            status = status,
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
}
