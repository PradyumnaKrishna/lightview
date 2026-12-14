// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.pipeline

import `in`.onpy.lightview.engine.backup.LibraryBackup
import `in`.onpy.lightview.engine.budget.DownloadBudget
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.db.PipelineCounts
import `in`.onpy.lightview.engine.io.LocalStorage
import `in`.onpy.lightview.engine.io.StorageFull
import `in`.onpy.lightview.engine.metadata.GeoPoint
import `in`.onpy.lightview.engine.metadata.MetadataProcessor
import `in`.onpy.lightview.engine.metadata.StopReason
import `in`.onpy.lightview.engine.places.PlaceProcessor
import `in`.onpy.lightview.engine.places.PlaceTable
import `in`.onpy.lightview.engine.preview.PreviewProcessor
import `in`.onpy.lightview.engine.scan.FeedReport
import `in`.onpy.lightview.engine.scan.ScanStatus
import `in`.onpy.lightview.engine.scan.Scanner
import `in`.onpy.lightview.engine.scan.SweepGuard
import `in`.onpy.lightview.engine.search.SearchDocs
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.store.KeptStore
import `in`.onpy.lightview.engine.store.Memo
import `in`.onpy.lightview.engine.store.TableChanges
import `in`.onpy.lightview.engine.user.UserData
import `in`.onpy.lightview.engine.work.Activity
import `in`.onpy.lightview.engine.work.WorkAttempts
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
    private val budget: () -> DownloadBudget,
    private val ownerIdle: suspend () -> Unit,
    private val attempts: WorkAttempts,
    private val activity: Activity,
    private val storage: LocalStorage,
    private val clock: Clock,
    private val requests: PipelineRequests,
    private val appRun: () -> Boolean,
    private val places: PlaceTable,
    private val previewsSince: () -> Long,
    private val dailyLimit: () -> Wait.DailyLimit,
    private val covered: () -> Set<String>,
    private val freshen: () -> Boolean,
    private val storagePaused: (StorageFull) -> Unit,
    private val alert: suspend () -> Unit,
) {
    @Volatile private var localDue = false

    @Volatile private var lookedAt: Instant? = null

    @Volatile private var phoneDue = false

    private fun sources() = database.librarySourceQueries.all().executeAsList()

    private fun remote() = sources().filter { it.on_phone == 0L }

    private fun onPhone() = sources().filter { it.on_phone != 0L }

    /** The phone's media changed, or access to it may have: its feed is read at once. */
    fun phoneChanged() {
        phoneDue = true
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

            private fun due(background: Boolean = !appRun()): List<Long> {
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

            override suspend fun later(): Instant? =
                if (appRun() && due(background = true).size > due(background = false).size) clock.instant() else null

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
                // Restored data waits for walks to settle whether any file takes it (dropUnmatched).
                if (changed || kept.restoredSince() != null) localDue = true
                // Every folder asked for was walked, or failed in a way its folder shows.
                if (asked != null) requests.update { if (it.walkSince == asked) it.copy(walkSince = null) else it }
                alert()
                return failed?.let { Pipeline.Slice.Problem(it.mayPassOnItsOwn, "walk: ${it.name}") }
                    ?: Pipeline.Slice.Done
            }
        }

    /**
     * Listing the phone costs no data and little time, so a walk runs whenever one is due, in any run, and
     * every file it no longer finds is asked about rather than the sweep held for the user. Details are read
     * from the files where they are, with nothing kept and no budget.
     */
    val phone =
        object : Pipeline.Stage {
            override val id = StageId.Phone

            override suspend fun pending(): Pipeline.Pending? {
                val ids = onPhone().map { it.id }
                val scanner = Scanner(database, clock)
                val walks = ids.count { scanner.needsWalk(it) }
                val details = counts().phone_details.toInt()
                return if (walks > 0 || details > 0 || (ids.isNotEmpty() && (phoneDue || ids.any(scanner::feedDue)))) {
                    Pipeline.Pending(walks + details)
                } else {
                    null
                }
            }

            override suspend fun slice(keepGoing: () -> Boolean): Pipeline.Slice {
                phoneDue = false
                val scanner = Scanner(database, clock, activity = activity, sweepGuard = SweepGuard.PROBES_ONLY)
                var failed: SourceError? = null
                var changed = false
                for (sourceId in onPhone().map { it.id }) {
                    val source = sourceOf(sourceId)
                    if (!scanner.needsWalk(sourceId)) {
                        when (val report = scanner.follow(sourceId, source)) {
                            is FeedReport.Read -> {
                                changed = changed || report.changedFiles
                            }

                            is FeedReport.Failed -> {
                                failed = report.error
                            }

                            FeedReport.Expired, FeedReport.NoFeed -> {}
                        }
                    }
                    if (scanner.needsWalk(sourceId)) {
                        val report = scanner.scan(sourceId, source) { keepGoing() }
                        changed = changed || report.changedFiles
                        if (report.status == ScanStatus.Running) {
                            if (report.cause == null) return Pipeline.Slice.More
                            failed = report.cause
                            continue
                        }
                    }
                    val read =
                        metadata(keeps = false).process(sourceId, source, budget = null) {
                            ownerIdle()
                            keepGoing()
                        }
                    changed = changed || read.processed > 0
                    when (val stop = read.stop) {
                        StopReason.Done, StopReason.BudgetSpent -> {}

                        StopReason.TimeUp -> {
                            return Pipeline.Slice.More.also { localDue = localDue || changed }
                        }

                        is StopReason.LocalResource -> {
                            return storageFull(stop.cause)
                        }

                        is StopReason.SourceUnavailable -> {
                            failed = stop.error
                        }
                    }
                }
                if (changed) localDue = true
                alert()
                return failed?.let { Pipeline.Slice.Problem(it.mayPassOnItsOwn, "phone: ${it.name}") }
                    ?: Pipeline.Slice.Done
            }
        }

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
                if (freshen()) return Pipeline.Slice.More
                val processor = metadata(keeps = true)
                val leave = covered()
                var failed: SourceError? = null
                try {
                    for (source in remote()) {
                        val report =
                            processor.process(source.id, sourceOf(source.id), budget(), leave) {
                                ownerIdle()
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

            private fun thumbnailsLeft() = counts().thumbnails.toInt()

            override suspend fun pending(): Pipeline.Pending? {
                val left = thumbnailsLeft()
                return if (left > 0 || localDue || maintenance.anyUnarchived() || lookForLocal()) {
                    Pipeline.Pending(left)
                } else {
                    null
                }
            }

            /** Local work no walk or read marks due, such as places left by a slice the process died in. */
            private fun lookForLocal(): Boolean {
                val now = clock.instant()
                if (lookedAt?.let { now < it + LOOK_AGAIN } == true) return false
                lookedAt = now
                val found =
                    PlaceProcessor(database, places).anyPending() ||
                        maintenance.anyLongGone() ||
                        maintenance.anyArchiveDue() ||
                        kept.restoredSince() != null ||
                        kept.wantsCompacting()
                if (found) localDue = true
                return found
            }

            override suspend fun slice(keepGoing: () -> Boolean): Pipeline.Slice {
                localDue = false
                maintenance.deleteLongGone()
                maintenance.settleArchive()
                if (!kept.compact(keepGoing)) {
                    localDue = true
                    return Pipeline.Slice.More
                }
                PlaceProcessor(database, places).process(keepGoing)
                // After details and places, so the first search after indexing has its words ready.
                SearchDocs(database).refresh()
                if (!keepGoing()) {
                    // Places may be left; thumbnails left are counted.
                    localDue = true
                    return Pipeline.Slice.More
                }
                backup.dropUnmatched()
                for (source in sources()) {
                    val report = previewProcessor.deriveThumbnails(source.id, keepGoing)
                    report.storageFull?.let { return storageFull(it) }
                    if (!report.finished) return Pipeline.Slice.More
                }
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
                            budget(),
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
                failed?.let { return Pipeline.Slice.Problem(it.mayPassOnItsOwn, "previews: ${it.name}") }
                // Download previews now is done once nothing is left to download.
                if (counts().masters == 0L) requests.update { it.copy(previewsNow = false) }
                return Pipeline.Slice.Done
            }
        }

    private companion object {
        val LOOK_AGAIN: Duration = Duration.ofDays(1)
    }

    private fun storageFull(cause: StorageFull): Pipeline.Slice {
        storagePaused(cause)
        return Pipeline.Slice.Waiting(Wait.StorageLow)
    }
}

/** Lost access or an expired sign-in waits for the user, so retrying it would only spend battery. */
private val SourceError.mayPassOnItsOwn: Boolean
    get() = this != SourceError.PermissionRevoked && this != SourceError.AuthExpired
