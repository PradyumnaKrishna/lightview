// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.scan

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.db.KnownForSource
import `in`.onpy.lightview.engine.source.Listing
import `in`.onpy.lightview.engine.source.MediaKind
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.SourceDir
import `in`.onpy.lightview.engine.source.SourceEntry
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.check
import `in`.onpy.lightview.engine.work.Activity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.time.Clock
import java.time.Duration
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/**
 * Brings the catalog in line with one source by mark and sweep. A walk lists one folder per
 * transaction and keeps its frontier in `walk_dir`, so a stopped or killed walk resumes.
 *
 * A walk lists one folder per transaction and keeps its frontier in `walk_dir`, so a
 * walk stopped by [scan]'s `shouldContinue`, cancelled, or killed with its process
 * resumes at its next folder on the next [scan], across as many passes as it needs.
 * Every file seen is stamped with the walk's generation (its run ID).
 *
 * Only after a walk that listed every folder (a folder that fails gets one more try)
 * are unseen files treated as moved or missing; absence from a partial listing
 * proves nothing, so an incomplete walk adds and updates but never hides. Missing
 * files are hidden, never deleted, so user data attached to their assets survives
 * until they return. When a folder fails and the source itself no longer answers
 * ([check]), the walk waits for it instead: it stays running, with the cause recorded.
 *
 * @param maxWalkAge a walk older than this is abandoned and started afresh: one
 *   stitched together over many days says little about any one moment.
 * @param freshAfter a complete walk is repeated once it is this old.
 * @param retryIncompleteAfter an incomplete walk is repeated once it is this old.
 * @param activity reports each folder as it is listed, for the app's Activity page.
 */
class Scanner(
    private val db: CatalogDatabase,
    private val clock: Clock = Clock.systemUTC(),
    private val newAssetId: () -> String = { UUID.randomUUID().toString() },
    private val maxWalkAge: Duration = Duration.ofDays(7),
    private val freshAfter: Duration = Duration.ofHours(20),
    private val retryIncompleteAfter: Duration = Duration.ofHours(6),
    private val activity: Activity = Activity(clock),
) {
    /**
     * Whether [sourceId] should be walked now: a walk is in progress, or the last one
     * is due for repeating, or [fresh] (the user asked to index now).
     */
    fun needsWalk(sourceId: Long, fresh: Boolean): Boolean {
        val last = db.scanRunQueries.latest(sourceId).executeAsOneOrNull() ?: return true
        val now = clock.millis()
        return when (ScanStatus.fromDb(last.status)) {
            ScanStatus.Running -> true
            ScanStatus.Complete -> fresh || last.started_at < now - freshAfter.toMillis()
            else -> fresh || (last.finished_at ?: 0) < now - retryIncompleteAfter.toMillis()
        }
    }

    /**
     * Walks [source], registered as library source [sourceId]: resumes its walk in
     * progress, or starts one. Lists folders until the walk ends, [shouldContinue]
     * returns false, or the source stops answering.
     *
     * @return the walk's state: [ScanStatus.Running] when it stopped part-way (its
     *   `cause` says why when it waits for its source), otherwise how it ended. An
     *   unexpected failure is recorded and returned as [ScanStatus.Failed]; work
     *   already committed stands.
     * @throws CancellationException with the walk left to resume.
     */
    suspend fun scan(
        sourceId: Long,
        source: MediaSource,
        shouldContinue: suspend () -> Boolean = { true },
    ): ScanReport {
        val runId = resumeOrStart(sourceId, source.root)
        return try {
            walk(sourceId, runId, source, shouldContinue) ?: finishWalk(sourceId, runId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val error = "${e.javaClass.simpleName}: ${e.message}".take(500)
            db.transaction {
                db.scanRunQueries.finish(ScanStatus.Failed.dbValue, clock.millis(), 0, 0, error, null, runId)
                db.walkQueries.finished(runId)
            }
            report(runId, failedDirs = emptyList())
        }
    }

    private fun resumeOrStart(sourceId: Long, root: SourceDir): Long =
        db.transactionWithResult {
            val now = clock.millis()
            val running = db.scanRunQueries.running(sourceId).executeAsOneOrNull()
            if (running != null &&
                running.started_at >= now - maxWalkAge.toMillis()
            ) {
                return@transactionWithResult running.id
            }
            running?.let { db.walkQueries.finished(it.id) }
            db.scanRunQueries.markAbandoned(now = now, sourceId = sourceId)
            db.scanRunQueries.start(sourceId, now)
            db.scanRunQueries
                .lastInsertedId()
                .executeAsOne()
                .also { db.walkQueries.addDir(it, root.id, root.path) }
        }

    private suspend fun walk(
        sourceId: Long,
        runId: Long,
        source: MediaSource,
        shouldContinue: suspend () -> Boolean,
    ): ScanReport? {
        // Loaded once so listing needs no per-file lookup query.
        val known =
            db.sourceObjectQueries
                .knownForSource(sourceId)
                .executeAsList()
                .associateBy { it.locator }
        // Files recorded by this call: a folder listed again (a retry) or a provider
        // reporting a file twice must not insert it twice.
        val recorded = HashSet<String>()
        while (true) {
            currentCoroutineContext().ensureActive()
            if (!shouldContinue()) return report(runId, failedDirs = emptyList())
            val next = db.walkQueries.nextPending(runId).executeAsOneOrNull()
            if (next == null) {
                if (db.walkQueries.retryFailed(runId).value == 0L) return null
                continue
            }
            val dir = SourceDir(next.dir_id, next.path)
            val work = activity.start(Activity.Stage.Listing, assetId = null, name = dir.path)
            val listing =
                try {
                    withContext(Dispatchers.IO) { source.list(dir) }
                } catch (e: Throwable) {
                    work.finish(Activity.Outcome.Stopped, e.message)
                    throw e
                }
            when (listing) {
                is Listing.Failed -> work.finish(Activity.Outcome.Failed, listing.error.name)
                is Listing.Listed -> work.finish(Activity.Outcome.Done, "${listing.files.size} files")
            }
            when (listing) {
                is Listing.Listed -> {
                    record(sourceId, runId, dir, listing, known, recorded)
                }

                is Listing.Failed -> {
                    val sourceDown =
                        if (dir ==
                            source.root
                        ) {
                            listing.error
                        } else {
                            withContext(Dispatchers.IO) { source.check() }
                        }
                    if (sourceDown != null) {
                        db.scanRunQueries.waiting(sourceDown.name, runId)
                        return report(runId, failedDirs = emptyList())
                    }
                    db.walkQueries.markFailed(listing.error.name, runId, dir.id)
                }
            }
        }
    }

    private fun record(
        sourceId: Long,
        runId: Long,
        dir: SourceDir,
        listing: Listing.Listed,
        known: Map<String, KnownForSource>,
        recorded: MutableSet<String>,
    ) {
        val tally = Tally()
        db.transaction {
            for (entry in listing.files) {
                val kind = MediaKind.fromName(entry.name)
                when {
                    kind == null -> tally.ignored++
                    recorded.add(entry.locator) -> record(sourceId, runId, entry, kind, known[entry.locator], tally)
                }
            }
            listing.dirs.forEach { db.walkQueries.addDir(runId, it.id, it.path) }
            if (listing.complete) {
                db.walkQueries.markDone(runId, dir.id)
            } else {
                db.walkQueries.markFailed(SourceError.Unknown.name, runId, dir.id)
            }
            db.scanRunQueries.addProgress(
                tally.seen,
                tally.added,
                tally.changed,
                tally.reappeared,
                tally.ignored,
                runId,
            )
        }
    }

    /** Ends a walk with no folder left: sweeps when every folder listed, then records the outcome. */
    private fun finishWalk(sourceId: Long, runId: Long): ScanReport {
        val failed = db.walkQueries.failed(runId).executeAsList()
        val complete = failed.isEmpty() && db.walkQueries.doneCount(runId).executeAsOne() > 0
        db.transaction {
            var moved = 0L
            var missing = 0L
            if (complete) {
                moved = relinkMoves(sourceId, runId)
                missing =
                    db.sourceObjectQueries.markMissing(now = clock.millis(), sourceId = sourceId, scan = runId).value
            }
            createAssets(sourceId)
            db.scanRunQueries.finish(
                status = (if (complete) ScanStatus.Complete else ScanStatus.Incomplete).dbValue,
                finishedAt = clock.millis(),
                moved = moved,
                missing = missing,
                error = if (complete) null else "${failed.size} folder(s) unreadable",
                cause = failed.firstOrNull()?.error,
                id = runId,
            )
            db.walkQueries.finished(runId)
        }
        return report(runId, failedDirs = failed.map { it.path })
    }

    private fun report(runId: Long, failedDirs: List<String>): ScanReport {
        val run = db.scanRunQueries.byId(runId).executeAsOne()
        return ScanReport(
            runId = runId,
            status = ScanStatus.fromDb(run.status),
            seen = run.seen,
            added = run.added,
            changed = run.changed,
            moved = run.moved,
            missing = run.missing,
            reappeared = run.reappeared,
            ignored = run.ignored,
            failedDirs = failedDirs,
            cause = run.cause?.let(SourceError::valueOf),
            error = run.error,
        )
    }

    private fun record(
        sourceId: Long,
        runId: Long,
        entry: SourceEntry,
        kind: MediaKind,
        existing: KnownForSource?,
        tally: Tally,
    ) {
        tally.seen++
        val modifiedAt = entry.modifiedAt.toEpochMilli()
        when {
            existing == null -> {
                db.sourceObjectQueries.insert(
                    source_id = sourceId,
                    locator = entry.locator,
                    remote_id = entry.remoteId,
                    name = entry.name,
                    parent_path = entry.parentPath,
                    kind = kind.dbValue,
                    size = entry.size,
                    modified_at = modifiedAt,
                    mime_type = entry.mimeType,
                    scan = runId,
                )
                tally.added++
            }

            existing.size != entry.size || existing.modified_at != modifiedAt -> {
                db.sourceObjectQueries.markChanged(
                    size = entry.size,
                    modifiedAt = modifiedAt,
                    mimeType = entry.mimeType,
                    remoteId = entry.remoteId,
                    scan = runId,
                    id = existing.id,
                )
                tally.changed++
                if (existing.missing_since != null) tally.reappeared++
            }

            else -> {
                db.sourceObjectQueries.markSeen(scan = runId, id = existing.id)
                if (existing.missing_since != null) tally.reappeared++
            }
        }
    }

    /**
     * Matches by kind, size and modified time, not name, so renames are caught too. Ambiguous
     * matches are left alone: a wrong relink would attach favorites to the wrong photo, whereas
     * a missed one only leaves an old asset missing.
     */
    private fun relinkMoves(sourceId: Long, runId: Long): Long {
        var moved = 0L
        val unseen =
            db.sourceObjectQueries
                .unseenInScan(sourceId, runId)
                .executeAsList()
                .groupBy { Triple(it.kind, it.size, it.modified_at) }
        val added =
            db.sourceObjectQueries
                .addedInScan(sourceId, runId)
                .executeAsList()
                .groupBy { Triple(it.kind, it.size, it.modified_at) }

        for ((key, newObjects) in added) {
            val oldObjects = unseen[key] ?: continue
            if (newObjects.size != 1 || oldObjects.size != 1) continue
            val old = oldObjects.single()
            val new = newObjects.single()
            db.assetQueries.relink(newObjectId = new.id, oldObjectId = old.id)
            // Same content, so processing done for the old revision still applies.
            db.sourceObjectQueries.setRevision(old.revision, new.id)
            db.sourceObjectQueries.delete(old.id)
            moved++
        }
        return moved
    }

    private fun createAssets(sourceId: Long) {
        val now = clock.millis()
        for (obj in db.sourceObjectQueries.withoutAsset(sourceId).executeAsList()) {
            db.assetQueries.insert(newAssetId(), obj.id, obj.kind, obj.modified_at, now)
        }
    }

    private class Tally {
        var seen = 0L
        var added = 0L
        var changed = 0L
        var reappeared = 0L
        var ignored = 0L
    }
}

/** Counts cover the whole walk so far, across every pass it took. */
data class ScanReport(
    val runId: Long,
    val status: ScanStatus,
    val seen: Long,
    val added: Long,
    val changed: Long,
    val moved: Long,
    val missing: Long,
    val reappeared: Long,
    val ignored: Long,
    val failedDirs: List<String>,
    val cause: SourceError?,
    val error: String?,
)

enum class ScanStatus(val dbValue: String) {
    Running("running"),
    Complete("complete"),
    Incomplete("incomplete"),
    Failed("failed"),
    Interrupted("interrupted"),
    ;

    companion object {
        fun fromDb(value: String): ScanStatus = entries.first { it.dbValue == value }
    }
}
