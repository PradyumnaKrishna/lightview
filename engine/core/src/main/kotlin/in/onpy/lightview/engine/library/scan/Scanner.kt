// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.scan
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.db.KnownForSource
import `in`.onpy.lightview.engine.catalog.db.SweepCandidates
import `in`.onpy.lightview.engine.data.db.IN_CHUNK
import `in`.onpy.lightview.engine.data.db.ScanStatus
import `in`.onpy.lightview.engine.source.Change
import `in`.onpy.lightview.engine.source.ChangeFeed
import `in`.onpy.lightview.engine.source.Changes
import `in`.onpy.lightview.engine.source.FeedCursor
import `in`.onpy.lightview.engine.source.Listing
import `in`.onpy.lightview.engine.source.MediaKind
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.Presence
import `in`.onpy.lightview.engine.source.SourceDir
import `in`.onpy.lightview.engine.source.SourceEntry
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.TrashMove
import `in`.onpy.lightview.engine.source.cause
import `in`.onpy.lightview.engine.source.check
import `in`.onpy.lightview.engine.work.Activity
import `in`.onpy.lightview.engine.work.StageId
import kotlinx.coroutines.CoroutineDispatcher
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
 * Only a walk that listed every folder may treat unseen files as moved or missing: absence
 * from a partial listing proves nothing. Missing files are hidden, never deleted, so user data
 * survives until they return. The sweep is guarded twice: one larger than [sweepGuard] waits
 * for the user, since an empty or truncated listing reported as success looks exactly like
 * that; a smaller one hides only files the source confirms gone ([MediaSource.probe]).
 */
class Scanner internal constructor(
    private val db: CatalogDatabase,
    private val clock: Clock = Clock.systemUTC(),
    private val activity: Activity = Activity(clock),
    private val sweepGuard: SweepGuard = SweepGuard(),
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    /**
     * [freshSince] (epoch millis) is compared with the last complete walk's start, so a request
     * the system restarts resumes or skips what it already walked instead of walking again.
     *
     * A walk due by age alone starts only in a [background] run, so the user rarely sees one,
     * unless it is [OVERDUE_AFTER]: an app kept open through every background run still walks.
     */
    fun needsWalk(sourceId: Long, freshSince: Long? = null, background: Boolean = true): Boolean {
        val last = db.scanRunQueries.latest(sourceId).executeAsOneOrNull() ?: return true
        if (db.librarySourceQueries.exclusionsUnplaced(sourceId).executeAsOne()) return true
        val now = clock.millis()
        val status = last.status
        if (status == ScanStatus.Running) return true
        if (freshSince != null && (status != ScanStatus.Complete || last.started_at < freshSince)) return true
        val due =
            when (status) {
                ScanStatus.Complete -> {
                    last.started_at < now - FRESH_AFTER.toMillis() ||
                        db.scanRunQueries.feedExpired(sourceId).executeAsOne()
                }

                ScanStatus.Incomplete -> {
                    // A folder that can't be decrypted or reached fails again until the user acts.
                    val passes =
                        db.walkQueries.failed(last.id).executeAsList().any {
                            it.error?.let(SourceError::of)?.passes
                                ?: true
                        }
                    if (passes) {
                        (last.finished_at ?: 0) < now - RETRY_INCOMPLETE_AFTER.toMillis()
                    } else {
                        last.started_at < now - FRESH_AFTER.toMillis()
                    }
                }

                else -> {
                    (last.finished_at ?: 0) < now - RETRY_INCOMPLETE_AFTER.toMillis()
                }
            }
        if (!due || background) return due
        val complete = db.scanRunQueries.lastComplete(sourceId).executeAsOneOrNull() ?: return true
        return complete < now - OVERDUE_AFTER.toMillis()
    }

    /**
     * @return [ScanStatus.Running] when the walk stopped part-way; an unexpected failure is
     *   returned as [ScanStatus.Failed], and work already committed stands.
     * @throws CancellationException with the walk left to resume.
     */
    suspend fun scan(sourceId: Long, source: MediaSource, keepGoing: suspend () -> Boolean = { true }): ScanReport {
        val resumes =
            db.scanRunQueries.running(sourceId).executeAsOneOrNull()?.let {
                it.started_at >= clock.millis() - MAX_WALK_AGE.toMillis()
            } == true
        val runId = resumeOrStart(sourceId, source.root, if (resumes) null else cursorBefore(sourceId, source))
        return try {
            walk(sourceId, runId, source, keepGoing) ?: finishWalk(sourceId, runId, source, keepGoing)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val error = "${e.javaClass.simpleName}: ${e.message}".take(500)
            db.transaction {
                db.scanRunQueries.finish(ScanStatus.Failed, clock.millis(), error, null, runId)
                db.walkQueries.finished(runId)
            }
            report(runId, failedDirs = emptyList())
        }
    }

    /** Taken before the walk starts, so the feed later reads every change made during it. */
    private suspend fun cursorBefore(sourceId: Long, source: MediaSource): String? =
        when (val cursor = (source as? ChangeFeed)?.let { withContext(io) { it.cursor() } }) {
            is FeedCursor.At -> {
                db.librarySourceQueries.setShared(if (cursor.shared) 1 else 0, sourceId)
                cursor.value
            }

            is FeedCursor.Failed -> {
                null
            }

            FeedCursor.NoFeed, null -> {
                db.scanRunQueries.noFeed(sourceId)
                null
            }
        }

    private fun resumeOrStart(sourceId: Long, root: SourceDir, cursor: String?): Long =
        db.transactionWithResult {
            val now = clock.millis()
            val running = db.scanRunQueries.running(sourceId).executeAsOneOrNull()
            if (running != null &&
                running.started_at >= now - MAX_WALK_AGE.toMillis()
            ) {
                return@transactionWithResult running.id
            }
            running?.let { db.walkQueries.finished(it.id) }
            db.scanRunQueries.markAbandoned(now = now, sourceId = sourceId)
            db.scanRunQueries.start(sourceId, now, cursor)
            db.scanRunQueries
                .lastInsertedId()
                .executeAsOne()
                .also { db.walkQueries.addDir(it, root.id, root.path) }
        }

    private suspend fun walk(
        sourceId: Long,
        runId: Long,
        source: MediaSource,
        keepGoing: suspend () -> Boolean,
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
            if (!keepGoing()) return report(runId, failedDirs = emptyList())
            // Reconnected meanwhile: [source] is the old place.
            if (db.scanRunQueries
                    .running(sourceId)
                    .executeAsOneOrNull()
                    ?.id != runId
            ) {
                return report(runId, failedDirs = emptyList())
            }
            val next = db.walkQueries.nextPending(runId).executeAsOneOrNull()
            if (next == null) {
                if (db.walkQueries.retryFailed(runId).value == 0L) return null
                continue
            }
            val dir = SourceDir(next.dir_id, next.path)
            val work = activity.start(StageId.Walk, assetId = null, name = dir.path)
            val listing =
                try {
                    withContext(io) { source.list(dir) }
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
                    db.record(sourceId, runId, dir, listing, known, recorded)
                }

                is Listing.Failed -> {
                    val sourceDown =
                        if (dir ==
                            source.root
                        ) {
                            listing.error
                        } else {
                            withContext(io) { source.check() }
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

    /** If [keepGoing] stops it while probing, the walk stays running and the next [scan] finishes it. */
    private suspend fun finishWalk(
        sourceId: Long,
        runId: Long,
        source: MediaSource,
        keepGoing: suspend () -> Boolean,
    ): ScanReport {
        val failed = db.walkQueries.failed(runId).executeAsList()
        val complete = failed.isEmpty() && db.walkQueries.doneCount(runId).executeAsOne() > 0
        if (!complete) {
            db.transaction {
                retireStaleTwins(sourceId)
                db.createAssets(sourceId)
                db.scanRunQueries.finish(
                    status = ScanStatus.Incomplete,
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
            !confirmGone(runId, source, candidates, keepGoing)
        ) {
            return report(runId, failedDirs = emptyList())
        }
        db.transaction {
            db.scanRunQueries.releaseHolds(sourceId)
            if (held) db.scanRunQueries.hold(candidates.size.toLong(), runId)
            retireStaleTwins(sourceId)
            db.createAssets(sourceId)
            db.scanRunQueries.finish(
                ScanStatus.Complete,
                clock.millis(),
                error = null,
                cause = null,
                id = runId,
            )
            db.scanRunQueries.feedFromWalk(sourceId = sourceId, id = runId, now = clock.millis())
            db.walkQueries.finished(runId)
        }
        return report(runId, failedDirs = emptyList())
    }

    /**
     * Each answer is committed as it comes, so a pass cut short keeps what it learnt; asking all
     * again each time, a large sweep over a slow source might never finish. Stops at the first
     * probe the source cannot answer, since the rest would fail alike.
     *
     * @return false when [keepGoing] stopped it before every candidate was asked.
     */
    private suspend fun confirmGone(
        runId: Long,
        source: MediaSource,
        candidates: List<SweepCandidates>,
        keepGoing: suspend () -> Boolean,
    ): Boolean {
        for (candidate in candidates) {
            currentCoroutineContext().ensureActive()
            if (!keepGoing()) return false
            when (withContext(io) { source.probe(candidate.locator) }) {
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

    private fun report(runId: Long, failedDirs: List<String>): ScanReport {
        val run = db.scanRunQueries.byId(runId).executeAsOne()
        return ScanReport(
            runId = runId,
            status = run.status,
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

    internal companion object {
        /** The open app walks a folder this late even though a walk due by age waits for a background run. */
        internal val OVERDUE_AFTER: Duration = Duration.ofDays(3)

        /** About one daily walk missed: a periodic run lands on a due walk within a day of [FRESH_AFTER]. */
        internal val LATE_AFTER: Duration = Duration.ofHours(48)
    }
}

/**
 * Shows changes between walks but never hides a file; only a complete listing does (a walk, or
 * [Sweep.absent] over every ID a source holds).
 */
class Feed internal constructor(
    private val db: CatalogDatabase,
    private val clock: Clock = Clock.systemUTC(),
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    fun due(sourceId: Long): Boolean =
        db.scanRunQueries.feedDue(sourceId, clock.millis() - FEED_EVERY.toMillis()).executeAsOne()

    /**
     * Records what changed since the stored cursor as a walk would, but hides nothing: removals are
     * left to a complete listing (the next walk, or [Sweep.absent]), which probes before hiding. The
     * cursor is stored in the same transaction as the changes, so a read cut short is read again harmlessly.
     *
     * Call only when no walk is due or under way ([Scanner.needsWalk]).
     */
    suspend fun follow(sourceId: Long, source: MediaSource): FeedReport {
        val cursor =
            db.scanRunQueries
                .storedCursor(sourceId)
                .executeAsOneOrNull()
                ?.cursor
        if (source !is ChangeFeed || cursor == null) return FeedReport.NoFeed
        val read =
            when (val changes = withContext(io) { source.changesSince(cursor) }) {
                is Changes.Read -> {
                    changes
                }

                Changes.Expired -> {
                    db.scanRunQueries.feedRead(cursor = null, now = clock.millis(), sourceId = sourceId)
                    return FeedReport.Expired
                }

                is Changes.Failed -> {
                    db.scanRunQueries.feedChecked(clock.millis(), sourceId)
                    return FeedReport.Failed(changes.error)
                }
            }
        val runId =
            db.scanRunQueries
                .latest(sourceId)
                .executeAsOne()
                .id
        val dirs =
            db.librarySourceQueries
                .dirs(sourceId)
                .executeAsList()
                .associateTo(HashMap()) { it.dir_id to it.path }
        val tally = Tally(runId)
        val recorded = HashSet<String>()
        val folders =
            ArrayDeque(
                read.changes.filterIsInstance<Change.Folder>().mapNotNull { folder ->
                    val parent = folder.parents.firstNotNullOfOrNull(dirs::get) ?: return@mapNotNull null
                    val path = if (parent.isEmpty()) folder.dir.path else "$parent/${folder.dir.path}"
                    SourceDir(folder.dir.id, path).takeIf { dirs[it.folderId] != path }
                },
            )
        var listed = 0
        while (folders.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            if (++listed > MAX_FEED_FOLDERS) {
                db.scanRunQueries.feedRead(cursor = null, now = clock.millis(), sourceId = sourceId)
                return FeedReport.Expired
            }
            val dir = folders.removeFirst()
            when (val listing = withContext(io) { source.list(dir) }) {
                is Listing.Failed -> {
                    db.scanRunQueries.feedChecked(clock.millis(), sourceId)
                    return FeedReport.Failed(listing.error)
                }

                is Listing.Listed -> {
                    db.transaction {
                        db.librarySourceQueries.putDir(sourceId, path = dir.path, dirId = dir.folderId)
                        for (entry in listing.files) {
                            val kind = MediaKind.fromName(entry.name) ?: continue
                            if (recorded.add(entry.locator)) {
                                db.record(sourceId, entry, kind, db.knownAt(sourceId, entry.locator), tally)
                            }
                        }
                    }
                    dirs[dir.folderId] = dir.path
                    folders += listing.dirs
                }
            }
        }
        db.transaction {
            for (change in read.changes) {
                if (change !is Change.File) continue
                // Outside the library, or moved out of it: the next complete walk settles it.
                val parent = change.parents.firstNotNullOfOrNull(dirs::get) ?: continue
                val kind = MediaKind.fromName(change.name) ?: continue
                if (!recorded.add(change.locator)) continue
                val entry =
                    SourceEntry(
                        change.locator,
                        change.name,
                        parent,
                        change.size,
                        change.modifiedAt,
                        change.mimeType,
                    )
                db.record(sourceId, entry, kind, db.knownAt(sourceId, change.locator), tally)
            }
            db.createAssets(sourceId)
            db.scanRunQueries.feedRead(read.cursor, clock.millis(), sourceId)
        }
        return FeedReport.Read(
            added = tally.added,
            changed = tally.changed,
            moved = tally.moved,
            removed = read.removed,
        )
    }

    /** The next look walks: what the feed said can't be followed further. */
    fun expire(sourceId: Long) {
        db.scanRunQueries.feedRead(cursor = null, now = clock.millis(), sourceId = sourceId)
    }
}

/** Every hide outside a walk: each on a probe's word, the user's yes or the user's own move. */
class Sweep internal constructor(
    private val db: CatalogDatabase,
    private val clock: Clock = Clock.systemUTC(),
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    /**
     * Hides the files the catalog shows that aren't among [present], every locator the source holds
     * now from one complete listing, each once a probe says it is gone, as a walk's sweep does. The
     * feed is expired first and its cursor put back only once every file was asked, so a sweep that
     * doesn't finish (stopped, failed, the process killed) leaves a walk due and no removal is lost.
     *
     * @return true when it hid any file.
     */
    suspend fun absent(sourceId: Long, source: MediaSource, present: Set<String>): Boolean {
        val cursor =
            db.scanRunQueries
                .storedCursor(sourceId)
                .executeAsOneOrNull()
                ?.cursor
        db.scanRunQueries.feedRead(cursor = null, now = clock.millis(), sourceId = sourceId)
        val candidates =
            db.sourceObjectQueries
                .presentObjects(sourceId)
                .executeAsList()
                .filter { it.locator !in present }
        var hidden = false
        for (candidate in candidates) {
            currentCoroutineContext().ensureActive()
            when (withContext(io) { source.probe(candidate.locator) }) {
                Presence.Gone -> {
                    db.sourceObjectQueries.markMissingById(clock.millis(), candidate.id)
                    hidden = true
                }

                Presence.Present -> {}

                is Presence.Unknown -> {
                    return hidden
                }
            }
        }
        cursor?.let { db.scanRunQueries.feedRead(it, clock.millis(), sourceId) }
        return hidden
    }

    /** Applying hides the held files without probing them: the user has decided. */
    fun resolveHeld(sourceId: Long, hide: Boolean): Long =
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
     * Showing a folder again releases a held sweep: that left the folder's files out, so applying it
     * now could hide more than it said.
     */
    fun release(sourceId: Long) {
        db.scanRunQueries.releaseHolds(sourceId)
    }

    /**
     * The phone's files the user moved into Android's trash, back out or deleted there ([move]). The store's feed would
     * notice only at the next walk, so the catalog follows at once: a trashed file is the user's own deletion, hidden as
     * gone.
     */
    fun trashed(objectIds: Collection<Long>, move: TrashMove) {
        db.transaction {
            objectIds.chunked(IN_CHUNK).forEach {
                when (move) {
                    TrashMove.ToTrash, TrashMove.Delete -> db.sourceObjectQueries.markTrashed(clock.millis(), it)
                    TrashMove.Restore -> db.sourceObjectQueries.markRestored(it)
                }
            }
        }
    }
}

private fun CatalogDatabase.record(
    sourceId: Long,
    runId: Long,
    dir: SourceDir,
    listing: Listing.Listed,
    known: MutableMap<String, KnownForSource>,
    recorded: MutableSet<String>,
) {
    val tally = Tally(runId)
    val relocating =
        librarySourceQueries
            .byId(sourceId)
            .executeAsOneOrNull()
            ?.relocating == 1L
    // Drive lets one folder hold two files of one name: those are never told apart by place.
    val sameNamed = listing.files.groupingBy { it.name to it.size }.eachCount()
    transaction {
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
                        existing == null && takeOver(sourceId, entry, kind, unique, relocating, known, tally)
                    if (!taken) record(sourceId, entry, kind, existing, tally)
                }
            }
        }
        // The root too: it tells a folder listed since folder_dir began (exclusionsUnplaced).
        if (dir.path.isEmpty()) librarySourceQueries.putDir(sourceId, path = "", dirId = dir.folderId)
        for (sub in listing.dirs) {
            walkQueries.addDir(runId, sub.id, sub.path)
            // By ID, so a folder hidden everywhere (folder_excluded) is found wherever it is now.
            librarySourceQueries.putDir(sourceId, path = sub.path, dirId = sub.folderId)
        }
        if (listing.complete) {
            walkQueries.markDone(runId, dir.id)
        } else {
            walkQueries.markFailed(SourceError.Unknown.name, runId, dir.id)
        }
        scanRunQueries.addProgress(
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
 * Moves the one old file [entry] clearly stands for to its new locator, so its asset and
 * choices stay, instead of a new file beside an old one later swept as gone. Drive gives a
 * file a new ID when it is uploaded again or its folder reconnected. A match is the one
 * unseen file at the same place, kind and size, unless Drive's duplicate names make place
 * prove nothing ([unique] false); in a reconnected folder, failing that, the one of the same
 * kind, size and modified time anywhere.
 *
 * @return false when no old file, or more than one, matches: then [entry] is new.
 */
private fun CatalogDatabase.takeOver(
    sourceId: Long,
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
            sourceObjectQueries
                .samePlaceCandidates(sourceId, entry.parentPath, entry.name, kind, entry.size, tally.runId)
                .executeAsList()
                .singleOrNull()
                ?.let { Taken(it.id, it.locator, it.missing_since) }
        } else {
            null
        }
    val sameTimes =
        if (samePlace == null && relocating) {
            sourceObjectQueries
                .relocationCandidates(sourceId, kind, entry.size, modifiedAt, tally.runId)
                .executeAsList()
                .singleOrNull()
                ?.let { Taken(it.id, it.locator, it.missing_since) }
        } else {
            null
        }
    val old = samePlace ?: sameTimes ?: return false
    sourceObjectQueries.relocate(entry.locator, entry.name, entry.parentPath, modifiedAt, tally.runId, old.id)
    known.remove(old.locator)
    tally.seen++
    tally.moved++
    if (old.missingSince != null) tally.reappeared++
    return true
}

private class Taken(val id: Long, val locator: String, val missingSince: Long?)

private fun CatalogDatabase.record(
    sourceId: Long,
    entry: SourceEntry,
    kind: MediaKind,
    existing: KnownForSource?,
    tally: Tally,
) {
    tally.seen++
    val modifiedAt = entry.modifiedAt.toEpochMilli()
    when {
        existing == null -> {
            sourceObjectQueries.insert(
                source_id = sourceId,
                locator = entry.locator,
                name = entry.name,
                parent_path = entry.parentPath,
                kind = kind,
                size = entry.size,
                modified_at = modifiedAt,
                scan = tally.runId,
            )
            tally.added++
        }

        existing.size != entry.size || existing.modified_at != modifiedAt -> {
            sourceObjectQueries.markChanged(
                name = entry.name,
                parentPath = entry.parentPath,
                size = entry.size,
                modifiedAt = modifiedAt,
                scan = tally.runId,
                id = existing.id,
            )
            tally.changed++
            if (existing.missing_since != null) tally.reappeared++
        }

        else -> {
            sourceObjectQueries.markSeen(entry.name, entry.parentPath, scan = tally.runId, id = existing.id)
            if (existing.name != entry.name || existing.parent_path != entry.parentPath) tally.moved++
            if (existing.missing_since != null) tally.reappeared++
        }
    }
}

private fun CatalogDatabase.knownAt(sourceId: Long, locator: String): KnownForSource? =
    sourceObjectQueries.knownAt(sourceId, locator).executeAsOneOrNull()?.let {
        KnownForSource(it.id, it.locator, it.name, it.parent_path, it.size, it.modified_at, it.missing_since)
    }

private fun CatalogDatabase.createAssets(sourceId: Long) {
    for (obj in sourceObjectQueries.withoutAsset(sourceId).executeAsList()) {
        assetQueries.insert(UUID.randomUUID().toString(), obj.id, obj.kind, obj.modified_at)
    }
}

private class Tally(val runId: Long) {
    var seen = 0L
    var added = 0L
    var changed = 0L
    var reappeared = 0L
    var ignored = 0L
    var moved = 0L
}

private const val MAX_FEED_FOLDERS = 100

/** A walk stitched together over longer than this says little about any one moment: it starts afresh. */
private val MAX_WALK_AGE: Duration = Duration.ofDays(7)

// Under a day, so a periodic run lands on a due walk daily; each walk lists every folder.
private val FRESH_AFTER: Duration = Duration.ofHours(20)
private val RETRY_INCOMPLETE_AFTER: Duration = Duration.ofHours(6)
private val FEED_EVERY: Duration = Duration.ofMinutes(15)

sealed interface FeedReport {
    /** @property removed some file left, which only [Sweep.absent] or a walk can name. */
    data class Read(val added: Long, val changed: Long, val moved: Long, val removed: Boolean = false) : FeedReport {
        val changedFiles: Boolean get() = added + changed + moved > 0
    }

    data object NoFeed : FeedReport

    data object Expired : FeedReport

    data class Failed(val error: SourceError) : FeedReport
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

    companion object {
        /** For a source whose probes are cheap and certain, such as the phone's: each file is asked instead. */
        val PROBES_ONLY = SweepGuard(maxShare = 1.0, maxFiles = Int.MAX_VALUE)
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
    val heldMissing: Long?,
    val failedDirs: List<String>,
    val cause: SourceError?,
    val error: String?,
) {
    val changedFiles: Boolean get() = added + changed + moved + missing + reappeared > 0
}
