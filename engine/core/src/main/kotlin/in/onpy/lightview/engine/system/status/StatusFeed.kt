// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.system.status

import app.cash.sqldelight.Query
import app.cash.sqldelight.coroutines.asFlow
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.db.FolderProgress
import `in`.onpy.lightview.engine.common.Basics
import `in`.onpy.lightview.engine.common.Today
import `in`.onpy.lightview.engine.data.db.Memo
import `in`.onpy.lightview.engine.data.db.TableChanges
import `in`.onpy.lightview.engine.data.kept.KeptStore
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.system.settings.EngineSettings
import `in`.onpy.lightview.engine.work.PERIODIC_EVERY
import `in`.onpy.lightview.engine.work.PipelineStatus
import `in`.onpy.lightview.engine.work.StageId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.withContext
import java.time.Instant
import `in`.onpy.lightview.engine.catalog.db.FolderStatus as FolderStatusRow

internal class StatusFeed(
    private val database: CatalogDatabase,
    private val kept: KeptStore,
    private val settings: Flow<EngineSettings>,
    private val pipeline: StateFlow<PipelineStatus>,
    private val phoneIndexing: StateFlow<Boolean>,
    private val storagePaused: Flow<Boolean>,
    private val basics: Basics,
) {
    private val today = Today(basics.clock, basics.zone)

    // Each reads every file, and most changes (a stage's progress, an attempt) alter none or one of them.
    private val folderRows =
        untilChanged(database.librarySourceQueries.folderStatus()) { _: Unit ->
            database.librarySourceQueries.folderStatus().executeAsList()
        }
    private val folderProgress =
        untilChanged(database.workQueries.folderProgress(0L)) { since: Long ->
            database.workQueries
                .folderProgress(since)
                .executeAsList()
                .associateBy { it.source_id }
        }
    private val masterBytes = untilChanged(kept.masterBytes()) { _: Unit -> kept.masterBytes().executeAsOne() }
    private val problemCount =
        untilChanged(database.workQueries.problemCount()) { _: Unit ->
            database.workQueries.problemCount().executeAsOne()
        }

    internal data class Inputs(
        val settings: EngineSettings,
        val storagePaused: Boolean,
        val pipeline: PipelineStatus,
        val phoneIndexing: Boolean,
    )

    /**
     * Emits whenever any input or watched status table changes, without running SQL queries.
     * Conflated so rapid writes during [Status.flow]'s pacing delay collapse into one read.
     */
    fun changes(): Flow<Inputs> =
        combine(
            combine(settings, storagePaused, pipeline, phoneIndexing, ::Inputs),
            dbChanges(),
        ) { inputs, _ -> inputs }.conflate()

    suspend fun read(inputs: Inputs): EngineStatus =
        withContext(basics.io) {
            val todayDate = today.date().toString()
            val folders = folders(inputs.settings.previewScope.since(today))
            val usage = database.downloadUsageQueries.recent().executeAsList()
            val unlisted = database.walkQueries.unlistedCount().executeAsOne()
            val pipeline = inputs.pipeline
            // A walk slice with no folder to walk only reads change feeds.
            val pipelineIndexing =
                pipeline.active.any {
                    it in LibraryStatus.INDEXING &&
                        !(it == StageId.Walk && pipeline.left(it) == 0)
                }
            EngineStatus(
                folders = folders,
                nextDailyRunAt = nextRun(),
                settings = inputs.settings,
                downloadedTodayBytes = usage.firstOrNull { it.day == todayDate }?.bytes ?: 0,
                keptMasterBytes = masterBytes(Unit),
                indexing = pipelineIndexing || inputs.phoneIndexing,
                downloadingPreviews = LibraryStatus.downloading(pipeline),
                pipeline = pipeline,
                problemFiles = problemCount(Unit),
                unlistedFolders = unlisted,
                storagePaused = inputs.storagePaused,
                phoneIndexing = inputs.phoneIndexing,
            )
        }

    // Android tells no job's next start, so it is counted from the last; none before the first.
    private fun nextRun(): Instant? =
        database.runLogQueries
            .lastPeriodicRun()
            .executeAsOne()
            .at
            ?.let { Instant.ofEpochMilli(it).plus(PERIODIC_EVERY) }
            ?.takeIf { it.isAfter(basics.clock.instant()) }

    // Read directly, so current right after a change, unlike flow's once a second.
    suspend fun folders(): List<FolderStatus> = folders(settings.first().previewScope.since(today))

    private fun folders(since: Long): List<FolderStatus> {
        val progress = folderProgress(since)
        return folderRows(Unit).map { it.toFolderStatus(progress[it.id]) }
    }

    private fun dbChanges(): Flow<Unit> =
        merge(
            database.librarySourceQueries.folderStatus().asFlow(),
            database.downloadUsageQueries.recent().asFlow(),
            database.workQueries.folderProgress(0L).asFlow(),
            kept.masterBytes().asFlow(),
            database.workQueries.problemCount().asFlow(),
            database.walkQueries.unlistedCount().asFlow(),
        ).map { }

    private fun FolderStatusRow.toFolderStatus(p: FolderProgress?) =
        FolderStatus(
            id = id,
            kind = kind,
            displayName = display_name,
            // A Live Photo's video is folded into its still, as the timeline shows it.
            presentFiles = present - motion_clips,
            videos = videos - motion_clips,
            missingFiles = missing_now,
            pendingMetadata = p?.pending ?: 0,
            unreadableFiles = p?.unreadable ?: 0,
            pendingThumbnails = p?.pending_thumbnails ?: 0,
            pendingMasters = p?.pending_masters ?: 0,
            tilesWaitingForMaster = p?.tiles_waiting ?: 0,
            heldMissing = held_missing ?: 0,
            lastScan = scanSummary(),
            shared = shared != 0L,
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

/** What [read] gave for the same argument, until a table [query] reads changes. */
private fun <K, V> untilChanged(query: Query<*>, read: (K) -> V): (K) -> V {
    val changes = TableChanges(query)
    val memo = Memo<Pair<Long, K>, V> { (_, key) -> read(key) }
    return { key -> memo[changes.count to key] }
}
