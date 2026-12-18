// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library

import `in`.onpy.lightview.engine.backup.file.LibraryBackup
import `in`.onpy.lightview.engine.browse.search.SearchDocs
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.db.PipelineCounts
import `in`.onpy.lightview.engine.data.choices.UserData
import `in`.onpy.lightview.engine.data.db.LocalStorage
import `in`.onpy.lightview.engine.data.db.Memo
import `in`.onpy.lightview.engine.data.db.StorageFull
import `in`.onpy.lightview.engine.data.db.TableChanges
import `in`.onpy.lightview.engine.data.kept.KeptStore
import `in`.onpy.lightview.engine.library.details.MetadataProcessor
import `in`.onpy.lightview.engine.library.details.PlaceProcessor
import `in`.onpy.lightview.engine.library.previews.PreviewProcessor
import `in`.onpy.lightview.engine.library.scan.FeedReport
import `in`.onpy.lightview.engine.library.scan.ScanStatus
import `in`.onpy.lightview.engine.library.scan.Scanner
import `in`.onpy.lightview.engine.library.tidy.Maintenance
import `in`.onpy.lightview.engine.media.places.PlaceTable
import `in`.onpy.lightview.engine.media.tags.GeoPoint
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.budget.DownloadBudget
import `in`.onpy.lightview.engine.work.Activity
import `in`.onpy.lightview.engine.work.Pipeline
import `in`.onpy.lightview.engine.work.PipelineRequests
import `in`.onpy.lightview.engine.work.StageId
import `in`.onpy.lightview.engine.work.StopReason
import `in`.onpy.lightview.engine.work.Wait
import `in`.onpy.lightview.engine.work.WorkAttempts
import `in`.onpy.lightview.engine.work.WorkRequests
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/** Every slice runs on an IO thread and yields to the user's own reads ([ownerIdle]) before each file. */
class LibraryStages(
    private val database: CatalogDatabase,
    private val kept: KeptStore,
    private val userData: UserData,
    private val sourceOf: (Long) -> MediaSource,
    private val previewProcessor: PreviewProcessor,
    private val maintenance: Maintenance,
    private val backup: LibraryBackup,
    private val budget: DownloadBudget,
    private val ownerIdle: suspend () -> Unit,
    private val attempts: WorkAttempts,
    private val activity: Activity,
    private val storage: LocalStorage,
    private val clock: Clock,
    private val requests: PipelineRequests,
    private val work: WorkRequests,
    private val places: PlaceTable,
    private val previewsSince: () -> Long,
    private val covered: () -> Set<String>,
    private val freshen: suspend () -> Unit,
    private val storagePaused: (StorageFull) -> Unit,
    private val alert: suspend () -> Unit,
) {
    @Volatile private var deriveDue = false

    /** Derive work no write marks due, such as places left by a slice the process died in. */
    private val deriveLook = DailyLook(clock) { PlaceProcessor(database, places).anyPending() }

    @Volatile private var tidyDue = false

    private val tidyLook =
        DailyLook(clock) {
            maintenance.anyLongGone() ||
                maintenance.anyArchiveDue() ||
                kept.restoredSince() != null ||
                kept.wantsCompacting()
        }

    private fun sources() = database.librarySourceQueries.all().executeAsList()

    private fun remote() = sources().filter { it.on_phone == 0L }

    /** The catalog changed outside the lanes (the phone's own photos): what derives from it is due. */
    fun catalogChanged() {
        deriveDue = true
    }

    private val catalogChanges =
        TableChanges(database.workQueries.pipelineCounts(0, 0), database.workQueries.workableDetailKeys(0))

    /** Also stale once a detail's backoff ends, as that file is due again. */
    private val counts =
        Memo<Pair<Long, Long>, PipelineCounts>(
            stale = { c -> c.details_retry_at?.let { clock.millis() >= it } ?: false },
        ) { (_, since) ->
            database.workQueries.pipelineCounts(now = clock.millis(), since = since).executeAsOne()
        }

    /** Asked at every step, so memoised. */
    private fun counts(): PipelineCounts = counts[catalogChanges.count to previewsSince()]

    private val detailsLeft =
        Memo<Triple<Long, Long?, Set<String>>, Int> { (_, _, leave) ->
            val due = counts().details.toInt()
            if (due == 0 || leave.isEmpty()) {
                due
            } else {
                database.workQueries
                    .workableDetailKeys(clock.millis())
                    .executeAsList()
                    .count { it !in leave }
            }
        }

    /** A folder may be removed while a slice runs; removing it does not wait for the slice. */
    private fun stillPresent(sourceId: Long) = database.librarySourceQueries.byId(sourceId).executeAsOneOrNull() != null

    /**
     * In the app's run a walk due by age waits; [later] then makes the app's leaving queue a
     * background run. Change feeds count as no folder to walk, so the status doesn't call them indexing.
     */
    val walk =
        object : Pipeline.Stage {
            override val id = StageId.Walk

            private fun due(background: Boolean = !work.appRun(id)): List<Long> {
                val since = requests.get().walkSince?.toEpochMilli()
                val scanner = Scanner(database, clock)
                return remote().map { it.id }.filter { scanner.needsWalk(it, since, background) }
            }

            private fun feeds(walks: List<Long>): List<Long> {
                val scanner = Scanner(database, clock)
                return remote().map { it.id }.filter { it !in walks && scanner.feedDue(it) }
            }

            override suspend fun pending(): Pipeline.Pending? {
                val walks = due()
                return if (walks.isNotEmpty() || feeds(walks).isNotEmpty()) Pipeline.Pending(walks.size) else null
            }

            override suspend fun later(): Instant? {
                val held = work.appRun(id) && due(background = true).size > due(background = false).size
                return if (held) clock.instant() else null
            }

            override suspend fun slice(keepGoing: () -> Boolean): Pipeline.Slice {
                val asked = requests.get().walkSince
                val due = due()
                val scanner = Scanner(database, clock, activity = activity)
                var failed: SourceError? = null
                var changed = false
                for (sourceId in feeds(due)) {
                    if (!keepGoing()) return Pipeline.Slice.More
                    when (val report = scanner.follow(sourceId, sourceOf(sourceId))) {
                        is FeedReport.Read -> {
                            changed = changed || report.changedFiles
                        }

                        is FeedReport.Failed -> {
                            failed = report.error
                        }

                        // A walk is due, which the next look finds.
                        FeedReport.Expired, FeedReport.NoFeed -> {}
                    }
                }
                for (sourceId in due) {
                    if (!keepGoing()) return Pipeline.Slice.More
                    if (!stillPresent(sourceId)) continue
                    val report =
                        scanner.scan(sourceId, sourceOf(sourceId)) {
                            ownerIdle()
                            keepGoing()
                        }
                    changed = changed || report.changedFiles
                    if (report.status == ScanStatus.Running) {
                        // Stopped by keepGoing: the walk resumes where it stopped.
                        if (report.cause == null) return Pipeline.Slice.More
                        failed = report.cause
                    }
                }
                if (changed) deriveDue = true
                // Restored data waits for walks to settle whether any file takes it (dropUnmatched).
                if (kept.restoredSince() != null) tidyDue = true
                // Every folder asked for was walked, or failed in a way its folder shows.
                if (asked != null) requests.update { if (it.walkSince == asked) it.copy(walkSince = null) else it }
                alert()
                return failed?.let { Pipeline.Slice.Problem(it.mayPassOnItsOwn, "walk: ${it.name}") }
                    ?: Pipeline.Slice.Done
            }
        }

    /** For the phone's own files, read where they are: nothing of them is kept. */
    fun phoneDetails() = metadata(keeps = false)

    private fun metadata(keeps: Boolean) =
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
            keeps = keeps,
        )

    /** Files an index in Drive covers are left to Fetch, so nothing is downloaded twice. */
    val details =
        object : Pipeline.Stage {
            override val id = StageId.Details

            private fun left(): Int = detailsLeft[Triple(catalogChanges.count, counts().details_retry_at, covered())]

            override suspend fun pending() = left().takeIf { it > 0 }?.let { Pipeline.Pending(it) }

            override suspend fun later(): Instant? = counts().details_retry_at?.let(Instant::ofEpochMilli)

            override suspend fun slice(keepGoing: () -> Boolean): Pipeline.Slice {
                freshen()
                val processor = metadata(keeps = true)
                val leave = covered()
                var failed: SourceError? = null
                try {
                    for (source in remote()) {
                        val report =
                            processor.process(source.id, sourceOf(source.id), budget, leave) {
                                ownerIdle()
                                keepGoing()
                            }
                        // Only raised, never cleared here: the phone's index raises it from another thread.
                        if (report.processed > 0) deriveDue = true
                        when (val stop = report.stop) {
                            StopReason.Done -> {}

                            StopReason.TimeUp -> {
                                return Pipeline.Slice.More
                            }

                            StopReason.BudgetSpent -> {
                                return Pipeline.Slice.Waiting(Wait.DailyLimit(budget.resetsAt()))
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

    val derive =
        object : Pipeline.Stage {
            override val id = StageId.Derive

            override suspend fun pending(): Pipeline.Pending? {
                val left = counts().thumbnails.toInt()
                if (deriveLook.found()) deriveDue = true
                val due = left > 0 || deriveDue || maintenance.anyUnarchived()
                return Pipeline.Pending(left).takeIf { due }
            }

            override suspend fun slice(keepGoing: () -> Boolean): Pipeline.Slice {
                deriveDue = false
                // At once, as the user waits for it; expiry is Tidy's.
                maintenance.restoreUnarchived()
                PlaceProcessor(database, places).process(keepGoing)
                // After details and places, so the first search after indexing has its words ready.
                SearchDocs(database).refresh()
                if (!keepGoing()) {
                    // Places may be left; thumbnails left are counted.
                    deriveDue = true
                    return Pipeline.Slice.More
                }
                for (source in sources()) {
                    val report = previewProcessor.deriveThumbnails(source.id, keepGoing)
                    report.storageFull?.let { return storageFull(it) }
                    if (!report.finished) return Pipeline.Slice.More
                }
                return Pipeline.Slice.Done
            }
        }

    /** Housekeeping nothing hurries, apart from the work that shows the library. */
    val tidy =
        object : Pipeline.Stage {
            override val id = StageId.Tidy

            override suspend fun pending(): Pipeline.Pending? {
                if (tidyLook.found()) tidyDue = true
                return Pipeline.Pending(null).takeIf { tidyDue }
            }

            // A VACUUM in compaction makes kept-store writers of other lanes wait for it; on the charger only.
            override suspend fun slice(keepGoing: () -> Boolean): Pipeline.Slice {
                tidyDue = false
                maintenance.deleteLongGone()
                maintenance.settleArchive()
                if (!kept.compact(keepGoing)) {
                    tidyDue = true
                    return Pipeline.Slice.More
                }
                backup.dropUnmatched()
                return Pipeline.Slice.Done
            }
        }

    val previews =
        object : Pipeline.Stage {
            override val id = StageId.Previews

            override suspend fun pending(): Pipeline.Pending? =
                counts().masters.takeIf { it > 0 }?.let { Pipeline.Pending(it.toInt()) }

            override suspend fun slice(keepGoing: () -> Boolean): Pipeline.Slice {
                val since = previewsSince()
                var failed: SourceError? = null
                for (source in remote()) {
                    val report =
                        previewProcessor.fetchMasters(
                            source.id,
                            sourceOf(source.id),
                            budget,
                            since = since,
                            // A narrower scope stops the slice at once; the next takes the new one.
                            keepGoing = {
                                ownerIdle()
                                keepGoing() && previewsSince() == since
                            },
                        )
                    when (val stop = report.stop) {
                        StopReason.Done -> {}

                        StopReason.TimeUp -> {
                            return Pipeline.Slice.More
                        }

                        StopReason.BudgetSpent -> {
                            return Pipeline.Slice.Waiting(Wait.DailyLimit(budget.resetsAt()))
                        }

                        is StopReason.LocalResource -> {
                            return storageFull(stop.cause)
                        }

                        is StopReason.SourceUnavailable -> {
                            failed = stop.error
                        }
                    }
                }
                failed?.let { return Pipeline.Slice.Problem(it.mayPassOnItsOwn, "previews: ${it.name}") }
                // Download previews now is done once nothing is left to download.
                if (counts().masters == 0L) requests.update { it.copy(previewsNow = false) }
                return Pipeline.Slice.Done
            }
        }

    /** What no write marks due, looked for at most once a day as it reads much of a database. */
    private class DailyLook(private val clock: Clock, private val look: () -> Boolean) {
        @Volatile private var lookedAt: Instant? = null

        fun found(): Boolean {
            val now = clock.instant()
            if (lookedAt?.let { now < it + EVERY } == true) return false
            lookedAt = now
            return look()
        }

        private companion object {
            val EVERY: Duration = Duration.ofDays(1)
        }
    }

    private fun storageFull(cause: StorageFull): Pipeline.Slice {
        storagePaused(cause)
        return Pipeline.Slice.Waiting(Wait.StorageLow)
    }
}

/** Lost access or an expired sign-in waits for the user, so retrying it would only spend battery. */
private val SourceError.mayPassOnItsOwn: Boolean
    get() = this != SourceError.PermissionRevoked && this != SourceError.AuthExpired
