// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.scan

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.db.KnownForSource
import `in`.onpy.lightview.engine.catalog.db.SweepCandidates
import `in`.onpy.lightview.engine.source.Listing
import `in`.onpy.lightview.engine.source.MediaKind
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.Presence
import `in`.onpy.lightview.engine.source.SourceDir
import `in`.onpy.lightview.engine.source.SourceEntry
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.cause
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
 * A [ChangeFeed] shows changes between walks but never hides a file; only a walk does.
 *
 * The sweep that hides unseen files is guarded twice. A sweep larger than
 * [sweepGuard] allows is held, not applied, until the user decides ([resolveHeldSweep]):
 * an empty or truncated listing reported as success looks exactly like that. A sweep
 * within it hides only the files the source confirms gone when asked directly
 * ([MediaSource.probe]); a file it cannot answer about waits for the next walk.
 *
 * @param maxWalkAge a walk older than this is abandoned and started afresh: one
 *   stitched together over many days says little about any one moment.
 * @param freshAfter a complete walk is repeated once it is this old, and so is an incomplete
 *   one whose folders failed for reasons that won't pass on their own ([SourceError.passes]).
 * @param retryIncompleteAfter any other incomplete walk is repeated once it is this old.
 * @param overdueAfter a walk due by age starts in any run, not only a background one, once
 *   the last complete walk is this old ([needsWalk]).
 * @param activity reports each folder as it is listed, for the app's Activity page.
 * @param sweepGuard how large a sweep may be before it waits for the user.
 */
class Scanner(
    private val db: CatalogDatabase,
    private val clock: Clock = Clock.systemUTC(),
    private val newAssetId: () -> String = { UUID.randomUUID().toString() },
    private val maxWalkAge: Duration = Duration.ofDays(7),
    // Under a day, so a periodic run lands on a due walk daily; each walk lists every folder.
    private val freshAfter: Duration = Duration.ofHours(20),
    private val retryIncompleteAfter: Duration = Duration.ofHours(6),
    private val overdueAfter: Duration = Duration.ofDays(3),
    private val activity: Activity = Activity(clock),
    private val sweepGuard: SweepGuard = SweepGuard(),
) {
    /**
     * Whether [sourceId] should be walked now: a walk is in progress, or the last one
     * is due for repeating, or the user asked to index at [freshSince] (epoch millis)
     * and no complete walk has started since. So a request the system restarts (after
     * an app update, say) resumes or skips what it already walked instead of walking
     * everything again. A folder with folders hidden everywhere that no walk has placed yet
     * (an upgraded or rebuilt catalog) is walked at once, so their files leave the timeline
     * and their reads.
     *
     * A walk due by age alone starts only in a [background] run, so the user rarely sees one,
     * unless it is [overdueAfter]: an app kept open through every background run still walks.
     */
    fun needsWalk(sourceId: Long, freshSince: Long? = null, background: Boolean = true): Boolean {
        val last = db.scanRunQueries.latest(sourceId).executeAsOneOrNull() ?: return true
        if (db.librarySourceQueries.exclusionsUnplaced(sourceId).executeAsOne()) return true
        val now = clock.millis()
        val status = ScanStatus.fromDb(last.status)
        if (status == ScanStatus.Running) return true
        if (freshSince != null && (status != ScanStatus.Complete || last.started_at < freshSince)) return true
        val due =
            when (status) {
                ScanStatus.Complete -> {
                    last.started_at < now - freshAfter.toMillis()
                }

                ScanStatus.Incomplete -> {
                    // A folder that can't be decrypted or reached fails again until the user acts.
                    val passes =
                        db.walkQueries.failed(last.id).executeAsList().any {
                            it.error?.let(SourceError::of)?.passes
                                ?: true
                        }
                    if (passes) {
                        (last.finished_at ?: 0) < now - retryIncompleteAfter.toMillis()
                    } else {
                        last.started_at < now - freshAfter.toMillis()
                    }
                }

                else -> {
                    (last.finished_at ?: 0) < now - retryIncompleteAfter.toMillis()
                }
            }
        if (!due || background) return due
        val complete = db.scanRunQueries.lastComplete(sourceId).executeAsOneOrNull() ?: return true
        return complete < now - overdueAfter.toMillis()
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
            walk(sourceId, runId, source, shouldContinue) ?: finishWalk(sourceId, runId, source, shouldContinue)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val error = "${e.javaClass.simpleName}: ${e.message}".take(500)
            db.transaction {
                db.scanRunQueries.finish(ScanStatus.Failed.dbValue, clock.millis(), error, null, runId)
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
        // A file taken over by a new locator leaves it: its old locator listed later is another file.
        val known =
            db.sourceObjectQueries
                .knownForSource(sourceId)
                .executeAsList()
                .associateByTo(HashMap()) { it.locator }
        // A retried folder or a provider reporting a file twice must not insert it twice.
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
                    work.finish(Activity.Outcome.Stopped)
                    throw e
                }
            when (listing) {
                is Listing.Failed -> work.finish(Activity.Outcome.Failed, Activity.Why.Source(listing.error.cause))
                is Listing.Listed -> work.finish(Activity.Outcome.Done)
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
        known: MutableMap<String, KnownForSource>,
        recorded: MutableSet<String>,
    ) {
        val tally = Tally()
        val relocating =
            db.librarySourceQueries
                .byId(sourceId)
                .executeAsOneOrNull()
                ?.relocating == 1L
        // Drive lets one folder hold two files of one name: those are never told apart by place.
        val sameNamed = listing.files.groupingBy { it.name to it.size }.eachCount()
        db.transaction {
            for (entry in listing.files) {
                val kind = MediaKind.fromName(entry.name)
                when {
                    kind == null -> {
                        tally.ignored++
                    }

                    recorded.add(entry.locator) -> {
                        val existing = known[entry.locator]
                        val unique = sameNamed.getValue(entry.name to entry.size) == 1
                        val taken =
                            existing == null && takeOver(sourceId, runId, entry, kind, unique, relocating, known, tally)
                        if (!taken) record(sourceId, runId, entry, kind, existing, tally)
                    }
                }
            }
            // The root too: it tells a folder listed since source_dir began (exclusionsUnplaced).
            if (dir.path.isEmpty()) db.librarySourceQueries.putDir(sourceId, dir.folderId, "")
            for (sub in listing.dirs) {
                db.walkQueries.addDir(runId, sub.id, sub.path)
                // By ID, so a folder hidden everywhere (excluded_dir) is found wherever it is now.
                db.librarySourceQueries.putDir(sourceId, sub.folderId, sub.path)
            }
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
                tally.moved,
                runId,
            )
        }
    }

    /**
     * Ends a walk with no folder left. When every folder listed, relinks moves, then
     * sweeps or holds the sweep; then records the outcome.
     *
     * If [shouldContinue] stops it while probing, the walk stays running and the next
     * [scan] finishes it again: moves already relinked stay relinked, and probing restarts.
     */
    private suspend fun finishWalk(
        sourceId: Long,
        runId: Long,
        source: MediaSource,
        shouldContinue: suspend () -> Boolean,
    ): ScanReport {
        val failed = db.walkQueries.failed(runId).executeAsList()
        val complete = failed.isEmpty() && db.walkQueries.doneCount(runId).executeAsOne() > 0
        if (!complete) {
            db.transaction {
                retireStaleTwins(sourceId)
                createAssets(sourceId)
                db.scanRunQueries.finish(
                    status = ScanStatus.Incomplete.dbValue,
                    finishedAt = clock.millis(),
                    error = "${failed.size} folder(s) unreadable",
                    cause = failed.firstOrNull()?.error,
                    id = runId,
                )
                db.walkQueries.finished(runId)
            }
            return report(runId, failedDirs = failed.map { it.path })
        }

        // Committed before probing, so probes ask only about files no move explains.
        db.transaction {
            db.scanRunQueries.addMoved(relinkMoves(sourceId, runId), runId)
            db.librarySourceQueries.relocated(sourceId)
        }
        val candidates = db.sourceObjectQueries.sweepCandidates(sourceId, runId).executeAsList()
        val held = sweepGuard.holds(candidates.size, db.sourceObjectQueries.presentCount(sourceId).executeAsOne())
        // A held sweep is not probed: hundreds of probes would only precede the user's
        // decision, and applying it needs none.
        if (!held &&
            !confirmGone(runId, source, candidates, shouldContinue)
        ) {
            return report(runId, failedDirs = emptyList())
        }
        db.transaction {
            db.scanRunQueries.releaseHolds(sourceId)
            if (held) db.scanRunQueries.hold(candidates.size.toLong(), runId)
            retireStaleTwins(sourceId)
            createAssets(sourceId)
            db.scanRunQueries.finish(
                ScanStatus.Complete.dbValue,
                clock.millis(),
                error = null,
                cause = null,
                id = runId,
            )
            db.walkQueries.finished(runId)
        }
        return report(runId, failedDirs = emptyList())
    }

    /**
     * Each answer is committed as it comes, so a pass cut short keeps what it learnt; asking all
     * again each time, a large sweep over a slow source might never finish. Stops at the first
     * probe the source cannot answer, since the rest would fail alike.
     *
     * @return false when [shouldContinue] stopped it before every candidate was asked.
     */
    private suspend fun confirmGone(
        runId: Long,
        source: MediaSource,
        candidates: List<SweepCandidates>,
        shouldContinue: suspend () -> Boolean,
    ): Boolean {
        for (candidate in candidates) {
            currentCoroutineContext().ensureActive()
            if (!shouldContinue()) return false
            when (withContext(Dispatchers.IO) { source.probe(candidate.locator) }) {
                Presence.Gone -> {
                    db.transaction {
                        db.sourceObjectQueries.markMissingById(clock.millis(), candidate.id)
                        db.scanRunQueries.addMissing(1, runId)
                    }
                }

                Presence.Present -> {
                    db.sourceObjectQueries.confirmPresent(runId, candidate.id)
                }

                is Presence.Unknown -> {
                    break
                }
            }
        }
        return true
    }

    /** Applying hides the held files without probing them: the user has decided. */
    fun resolveHeldSweep(sourceId: Long, hide: Boolean): Long =
        db.transactionWithResult {
            val held = db.scanRunQueries.held(sourceId).executeAsOneOrNull() ?: return@transactionWithResult 0L
            val hidden =
                if (hide) {
                    db.sourceObjectQueries.markMissing(now = clock.millis(), sourceId = sourceId, scan = held.id).value
                } else {
                    0L
                }
            db.scanRunQueries.addMissing(hidden, held.id)
            hidden
        }

    /**
     * Walks still list a skipped folder, for the folders inside it, but never sweep its files.
     * Showing it again releases a held sweep: that left the folder's files out, so applying it
     * now could hide more than it said.
     *
     * @param path below the folder's root, as walks name it (`"2024/Trip"`); not the root itself.
     */
    fun skipFolder(sourceId: Long, path: String, skipped: Boolean) {
        require(path.isNotEmpty()) { "The library folder itself can't be skipped" }
        db.transaction {
            if (skipped) {
                db.librarySourceQueries.skip(sourceId, path)
            } else {
                db.librarySourceQueries.unskip(sourceId, path)
                db.scanRunQueries.releaseHolds(sourceId)
            }
        }
    }

    /** A held sweep is released for the reason [skipFolder] gives. */
    fun folderShown(sourceId: Long) {
        db.scanRunQueries.releaseHolds(sourceId)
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
            heldMissing = run.held_missing,
            failedDirs = failedDirs,
            cause = run.cause?.let(SourceError::of),
            error = run.error,
        )
    }

    /**
     * Moves the one old file [entry] clearly stands for to its new locator, so its asset and
     * choices stay, instead of a new file beside an old one later swept as gone. Drive gives a
     * file a new ID when it is uploaded again or its folder reconnected. A match is the one
     * unseen file at the same place, kind and size, unless Drive's duplicate names make place
     * prove nothing ([unique] false); in a reconnected folder, failing that, the one of the same
     * kind, size and modified time anywhere.
     *
     * @return false when no old file, or more than one, matches: then [entry] is new.
     */
    private fun takeOver(
        sourceId: Long,
        runId: Long,
        entry: SourceEntry,
        kind: MediaKind,
        unique: Boolean,
        relocating: Boolean,
        known: MutableMap<String, KnownForSource>,
        tally: Tally,
    ): Boolean {
        val modifiedAt = entry.modifiedAt.toEpochMilli()
        val samePlace =
            if (unique) {
                db.sourceObjectQueries
                    .samePlaceCandidates(sourceId, entry.parentPath, entry.name, kind.dbValue, entry.size, runId)
                    .executeAsList()
                    .singleOrNull()
                    ?.let { Taken(it.id, it.locator, it.missing_since) }
            } else {
                null
            }
        val sameTimes =
            if (samePlace == null && relocating) {
                db.sourceObjectQueries
                    .relocationCandidates(sourceId, kind.dbValue, entry.size, modifiedAt, runId)
                    .executeAsList()
                    .singleOrNull()
                    ?.let { Taken(it.id, it.locator, it.missing_since) }
            } else {
                null
            }
        val old = samePlace ?: sameTimes ?: return false
        db.sourceObjectQueries.relocate(entry.locator, entry.name, entry.parentPath, modifiedAt, runId, old.id)
        known.remove(old.locator)
        tally.seen++
        tally.moved++
        if (old.missingSince != null) tally.reappeared++
        return true
    }

    private class Taken(val id: Long, val locator: String, val missingSince: Long?)

    /**
     * Stale twins are rows marked missing while their file is present under another locator.
     * Deleting their assets loses no choice: choices are keyed by content fingerprint.
     */
    private fun retireStaleTwins(sourceId: Long) {
        val pairs =
            db.sourceObjectQueries
                .staleTwins(sourceId)
                .executeAsList()
                .distinctBy { it.stale_id }
        for (pair in pairs) {
            db.assetQueries.relinkToTwin(twinId = pair.twin_id, staleId = pair.stale_id)
            db.assetQueries.deleteOfObjects(listOf(pair.stale_id))
            db.sourceObjectQueries.delete(pair.stale_id)
        }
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
                    name = entry.name,
                    parent_path = entry.parentPath,
                    kind = kind.dbValue,
                    size = entry.size,
                    modified_at = modifiedAt,
                    scan = runId,
                )
                tally.added++
            }

            existing.size != entry.size || existing.modified_at != modifiedAt -> {
                db.sourceObjectQueries.markChanged(
                    name = entry.name,
                    parentPath = entry.parentPath,
                    size = entry.size,
                    modifiedAt = modifiedAt,
                    scan = runId,
                    id = existing.id,
                )
                tally.changed++
                if (existing.missing_since != null) tally.reappeared++
            }

            else -> {
                db.sourceObjectQueries.markSeen(entry.name, entry.parentPath, scan = runId, id = existing.id)
                if (existing.name != entry.name || existing.parent_path != entry.parentPath) tally.moved++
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
            db.sourceObjectQueries.delete(old.id)
            moved++
        }
        return moved
    }

    private fun createAssets(sourceId: Long) {
        for (obj in db.sourceObjectQueries.withoutAsset(sourceId).executeAsList()) {
            db.assetQueries.insert(newAssetId(), obj.id, obj.kind, obj.modified_at)
        }
    }

    private class Tally {
        var seen = 0L
        var added = 0L
        var changed = 0L
        var reappeared = 0L
        var ignored = 0L
        var moved = 0L
    }
}

/**
 * How large a sweep may be before the user must approve it. An empty or truncated listing that
 * reports success would otherwise hide much of a library at once, while deleting a few photos
 * from a small folder should not need asking.
 */
data class SweepGuard(val maxShare: Double = 0.05, val maxFiles: Int = 500, val minFiles: Int = 20) {
    fun holds(candidates: Int, present: Long): Boolean =
        candidates > maxFiles ||
            (candidates > present * maxShare && (candidates >= minFiles || candidates >= present))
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
    val heldMissing: Long?,
    val failedDirs: List<String>,
    val cause: SourceError?,
    val error: String?,
) {
    val changedFiles: Boolean get() = added + changed + moved + missing + reappeared > 0
}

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
