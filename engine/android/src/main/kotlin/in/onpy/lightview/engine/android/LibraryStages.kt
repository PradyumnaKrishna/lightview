// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import `in`.onpy.lightview.engine.backup.LibraryBackup
import `in`.onpy.lightview.engine.budget.DownloadBudget
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.io.LocalStorage
import `in`.onpy.lightview.engine.io.StorageFull
import `in`.onpy.lightview.engine.metadata.GeoPoint
import `in`.onpy.lightview.engine.metadata.MetadataProcessor
import `in`.onpy.lightview.engine.metadata.StopReason
import `in`.onpy.lightview.engine.pipeline.Maintenance
import `in`.onpy.lightview.engine.pipeline.Pipeline
import `in`.onpy.lightview.engine.pipeline.StageId
import `in`.onpy.lightview.engine.pipeline.Wait
import `in`.onpy.lightview.engine.places.PlaceProcessor
import `in`.onpy.lightview.engine.places.Places
import `in`.onpy.lightview.engine.preview.PreviewProcessor
import `in`.onpy.lightview.engine.scan.ScanStatus
import `in`.onpy.lightview.engine.scan.Scanner
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.store.KeptStore
import `in`.onpy.lightview.engine.user.UserData
import `in`.onpy.lightview.engine.work.Activity
import `in`.onpy.lightview.engine.work.WorkAttempts
import java.lang.ref.SoftReference
import java.time.Clock
import java.time.ZoneId

/**
 * The pipeline's stages over the library's own folders: [walk], [details], [local] and
 * [previews]. Each finds its work in the catalog (and a walk asked for in [requests]), so a
 * slice that stops leaves its work for the next. Every slice runs on an IO thread, and
 * yields to the user's own reads ([OwnerReads.awaitIdle]) before each file.
 */
internal class LibraryStages(
    private val database: CatalogDatabase,
    private val kept: KeptStore,
    private val userData: UserData,
    private val sourceOf: (Long) -> MediaSource,
    private val previewProcessor: PreviewProcessor,
    private val maintenance: Maintenance,
    private val backup: LibraryBackup,
    private val budget: () -> DownloadBudget,
    private val reads: OwnerReads,
    private val attempts: WorkAttempts,
    private val activity: Activity,
    private val storage: LocalStorage,
    private val clock: Clock,
    private val requests: PipelineRequests,
    /** The bundled place table; loaded at most once while memory allows. */
    private val loadPlaces: () -> Places,
    private val previewsSince: () -> Long,
    private val dailyLimit: () -> Wait.DailyLimit,
    private val covered: () -> Set<String>,
    /** Records that work stopped because a write found storage full; cleared once the gate finds space. */
    private val storagePaused: (StorageFull) -> Unit,
    private val alert: suspend () -> Unit,
) {
    /** Local work is due: something new was listed or read since it last finished. */
    @Volatile private var localDue = true

    private var placeTable: SoftReference<Places>? = null

    private fun places(): Places = placeTable?.get() ?: loadPlaces().also { placeTable = SoftReference(it) }

    private fun sources() = database.librarySourceQueries.all().executeAsList()

    /** A folder may be removed while a slice runs; removing it does not wait for the slice. */
    private fun stillPresent(sourceId: Long) = database.librarySourceQueries.byId(sourceId).executeAsOneOrNull() != null

    /** Listing folders: those due a walk, and every folder not listed since a walk was asked for. */
    val walk =
        object : Pipeline.Stage {
            override val id = StageId.Walk

            private fun due(): List<Long> {
                val since = requests.get().walkSince?.toEpochMilli()
                val scanner = Scanner(database, clock)
                return sources().map { it.id }.filter { scanner.needsWalk(it, since) }
            }

            override suspend fun pending() = due().size.takeIf { it > 0 }?.let { Pipeline.Pending(it) }

            override suspend fun slice(keepGoing: () -> Boolean, progress: (Int, Int) -> Unit): Pipeline.Slice {
                val asked = requests.get().walkSince
                val due = due()
                val scanner = Scanner(database, clock, activity = activity)
                var failed: SourceError? = null
                for ((i, sourceId) in due.withIndex()) {
                    progress(i, due.size)
                    if (!keepGoing()) return Pipeline.Slice.More
                    if (!stillPresent(sourceId)) continue
                    val report =
                        scanner.scan(sourceId, sourceOf(sourceId)) {
                            reads.awaitIdle()
                            keepGoing()
                        }
                    if (report.status == ScanStatus.Running) {
                        // Stopped by keepGoing: the walk resumes where it stopped.
                        if (report.cause == null) return Pipeline.Slice.More
                        failed = report.cause
                    }
                }
                localDue = true
                // Every folder asked for was walked, or failed in a way its folder shows.
                if (asked != null) requests.update { if (it.walkSince == asked) it.copy(walkSince = null) else it }
                alert()
                return failed?.let { Pipeline.Slice.Problem(it.mayPassOnItsOwn, "walk: ${it.name}") }
                    ?: Pipeline.Slice.Done
            }
        }

    /**
     * Reading details from originals, but for files whose details an index in Drive lists
     * ([covered]): Fetch takes those, so nothing is downloaded twice, and the rest go on.
     */
    val details =
        object : Pipeline.Stage {
            override val id = StageId.Details

            private fun left(): Int {
                val due =
                    database.assetMetadataQueries
                        .progress()
                        .executeAsList()
                        .sumOf { it.pending ?: 0 }
                        .toInt()
                val leave = covered()
                if (due == 0 || leave.isEmpty()) return due
                return (
                    due -
                        database.assetMetadataQueries
                            .dueKeys()
                            .executeAsList()
                            .count { it in leave }
                ).coerceAtLeast(
                    0,
                )
            }

            override suspend fun pending() = left().takeIf { it > 0 }?.let { Pipeline.Pending(it) }

            override suspend fun slice(keepGoing: () -> Boolean, progress: (Int, Int) -> Unit): Pipeline.Slice {
                val processor =
                    MetadataProcessor(
                        database,
                        kept,
                        userData,
                        { p: GeoPoint -> places().zoneAt(p.latitude, p.longitude) },
                        clock,
                        attempts,
                        activity,
                        ZoneId.systemDefault(),
                        storage = storage,
                    )
                val total = left()
                val leave = covered()
                var done = 0
                var failed: SourceError? = null
                try {
                    for (source in sources()) {
                        val report =
                            processor.process(source.id, sourceOf(source.id), budget(), leave) {
                                reads.awaitIdle()
                                progress(done++, total)
                                keepGoing()
                            }
                        localDue = localDue || report.processed > 0
                        when (val stop = report.stop) {
                            StopReason.Done -> {}

                            StopReason.TimeUp -> {
                                return Pipeline.Slice.More
                            }

                            StopReason.BudgetSpent -> {
                                return Pipeline.Slice.Waiting(dailyLimit())
                            }

                            is StopReason.LocalResource -> {
                                return storageFull(stop.cause)
                            }

                            is StopReason.SourceUnavailable -> {
                                failed = stop.error
                            }
                        }
                    }
                } finally {
                    alert()
                }
                return failed?.let { Pipeline.Slice.Problem(it.mayPassOnItsOwn, "details: ${it.name}") }
                    ?: Pipeline.Slice.Done
            }
        }

    val local =
        object : Pipeline.Stage {
            override val id = StageId.Local

            private fun thumbnailsLeft() =
                database.previewQueries
                    .progress(previewsSince())
                    .executeAsList()
                    .sumOf { it.pending_thumbnails }
                    .toInt()

            override suspend fun pending(): Pipeline.Pending? {
                val left = thumbnailsLeft()
                return if (localDue || left > 0) Pipeline.Pending(left) else null
            }

            override suspend fun slice(keepGoing: () -> Boolean, progress: (Int, Int) -> Unit): Pipeline.Slice {
                localDue = false
                maintenance.deleteLongGone()
                PlaceProcessor(database, loadPlaces = ::places).process(keepGoing)
                backup.dropUnmatched()
                val total = thumbnailsLeft()
                var made = 0
                for (source in sources()) {
                    val report = previewProcessor.deriveThumbnails(source.id, keepGoing)
                    made += report.fromMasters + report.fromEmbedded
                    progress(made, total)
                    report.storageFull?.let { return storageFull(it) }
                    if (!report.finished) return Pipeline.Slice.More
                }
                return Pipeline.Slice.Done
            }
        }

    val previews =
        object : Pipeline.Stage {
            override val id = StageId.Previews

            override suspend fun pending(): Pipeline.Pending? {
                val since = previewsSince()
                if (!database.previewQueries.anyPendingMaster(since).executeAsOne()) {
                    // Download previews now is done once nothing is left to download.
                    requests.update { it.copy(previewsNow = false) }
                    return null
                }
                val left =
                    database.previewQueries
                        .progress(since)
                        .executeAsList()
                        .sumOf { it.pending_masters }
                return Pipeline.Pending(left.toInt())
            }

            override suspend fun slice(keepGoing: () -> Boolean, progress: (Int, Int) -> Unit): Pipeline.Slice {
                val since = previewsSince()
                val total = pending()?.left ?: 0
                var kept = 0
                var failed: SourceError? = null
                for (source in sources()) {
                    val report =
                        previewProcessor.fetchMasters(
                            source.id,
                            sourceOf(source.id),
                            budget(),
                            since = since,
                            // A narrower scope stops the slice at once; the next takes the new one.
                            shouldContinue = {
                                reads.awaitIdle()
                                keepGoing() && previewsSince() == since
                            },
                            onProgress = { progress(kept + it.kept, total) },
                        )
                    kept += report.kept
                    when (val stop = report.stop) {
                        StopReason.Done -> {}

                        StopReason.TimeUp -> {
                            return Pipeline.Slice.More
                        }

                        StopReason.BudgetSpent -> {
                            return Pipeline.Slice.Waiting(dailyLimit())
                        }

                        is StopReason.LocalResource -> {
                            return storageFull(stop.cause)
                        }

                        is StopReason.SourceUnavailable -> {
                            failed = stop.error
                        }
                    }
                }
                return failed?.let { Pipeline.Slice.Problem(it.mayPassOnItsOwn, "previews: ${it.name}") }
                    ?: Pipeline.Slice.Done
            }
        }

    private fun storageFull(cause: StorageFull): Pipeline.Slice {
        storagePaused(cause)
        return Pipeline.Slice.Waiting(Wait.StorageLow)
    }
}
