// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.scan
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.db.KnownForSource
import `in`.onpy.lightview.engine.catalog.db.SweepCandidates
import `in`.onpy.lightview.engine.data.db.IN_CHUNK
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
 *
 * A [ChangeFeed] shows changes between walks but never hides a file; only a complete listing does
 * (a walk, or [sweepAbsent] over every ID a source holds).
 *
 * @param maxWalkAge a walk stitched together over longer than this says little about any one
 *   moment, so it is abandoned and started afresh.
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
    private val feedEvery: Duration = Duration.ofMinutes(15),
    private val activity: Activity = Activity(clock),
    private val sweepGuard: SweepGuard = SweepGuard(),
) {
    /**
     * [freshSince] (epoch millis) is compared with the last complete walk's start, so a request
     * the system restarts resumes or skips what it already walked instead of walking again.
     *
     * A walk due by age alone starts only in a [background] run, so the user rarely sees one,
     * unless it is [overdueAfter]: an app kept open through every background run still walks.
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
                    last.started_at < now - freshAfter.toMillis() ||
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
     * @return [ScanStatus.Running] when the walk stopped part-way; an unexpected failure is
     *   returned as [ScanStatus.Failed], and work already committed stands.
     * @throws CancellationException with the walk left to resume.
     */
    suspend fun scan(sourceId: Long, source: MediaSource, keepGoing: suspend () -> Boolean = { true }): ScanReport {
        val resumes =
            db.scanRunQueries.running(sourceId).executeAsOneOrNull()?.let {
                it.started_at >= clock.millis() - maxWalkAge.toMillis()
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
        when (val cursor = (source as? ChangeFeed)?.let { withContext(Dispatchers.IO) { it.cursor() } }) {
            is FeedCursor.At -> {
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
                running.started_at >= now - maxWalkAge.toMillis()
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
            val next = db.walkQueries.nextPending(runId).executeAsOneOrNull()
            if (next == null) {
                if (db.walkQueries.retryFailed(runId).value == 0L) return null
                continue
            }
            val dir = SourceDir(next.dir_id, next.path)
            val work = activity.start(StageId.Walk, assetId = null, name = dir.path)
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
            if (dir.path.isEmpty()) db.librarySourceQueries.putDir(sourceId, path = "", dirId = dir.folderId)
            for (sub in listing.dirs) {
                db.walkQueries.addDir(runId, sub.id, sub.path)
                // By ID, so a folder hidden everywhere (excluded_dir) is found wherever it is now.
                db.librarySourceQueries.putDir(sourceId, path = sub.path, dirId = sub.folderId)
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
                createAssets(sourceId)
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
            createAssets(sourceId)
            db.scanRunQueries.finish(
                ScanStatus.Complete,
                clock.millis(),
                error = null,
                cause = null,
                id = runId,
            )
            db.scanRunQueries.feedFromWalk(sourceId, clock.millis(), runId)
            db.walkQueries.finished(runId)
        }
        return report(runId, failedDirs = emptyList())
    }

    fun feedDue(sourceId: Long): Boolean =
        db.scanRunQueries.feedDue(sourceId, clock.millis() - feedEvery.toMillis()).executeAsOne()

    /**
     * Records what changed since the stored cursor as a walk would, but hides nothing: removals are
     * left to a complete listing (the next walk, or [sweepAbsent]), which probes before hiding. The cursor is stored in the
     * same transaction as the changes, so a read cut short is read again harmlessly.
     *
     * Call only when no walk is due or under way ([needsWalk]).
     */
    suspend fun follow(sourceId: Long, source: MediaSource): FeedReport {
        val cursor =
            db.scanRunQueries
                .storedCursor(sourceId)
                .executeAsOneOrNull()
                ?.cursor
        if (source !is ChangeFeed || cursor == null) return FeedReport.NoFeed
        val read =
            when (val changes = withContext(Dispatchers.IO) { source.changesSince(cursor) }) {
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
        val tally = Tally()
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
            when (val listing = withContext(Dispatchers.IO) { source.list(dir) }) {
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
                                record(sourceId, runId, entry, kind, knownAt(sourceId, entry.locator), tally)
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
                        change.locator,
                        change.name,
                        parent,
                        change.size,
                        change.modifiedAt,
                        change.mimeType,
                    )
                record(sourceId, runId, entry, kind, knownAt(sourceId, change.locator), tally)
            }
            createAssets(sourceId)
            db.scanRunQueries.feedRead(read.cursor, clock.millis(), sourceId)
        }
        return FeedReport.Read(
            added = tally.added,
            changed = tally.changed,
            moved = tally.moved,
            removed = read.removed,
        )
    }

    /**
     * Hides the files the catalog shows that aren't among [present], every locator the source holds
     * now from one complete listing, each once a probe says it is gone, as a walk's sweep does. The
     * feed is expired first and its cursor put back only once every file was asked, so a sweep that
     * doesn't finish (stopped, failed, the process killed) leaves a walk due and no removal is lost.
     *
     * @return true when it hid any file.
     */
    suspend fun sweepAbsent(sourceId: Long, source: MediaSource, present: Set<String>): Boolean {
        val cursor =
            db.scanRunQueries
                .storedCursor(sourceId)
                .executeAsOneOrNull()
                ?.cursor
        expireFeed(sourceId)
        val candidates =
            db.sourceObjectQueries
                .presentObjects(sourceId)
                .executeAsList()
                .filter { it.locator !in present }
        var hidden = false
        for (candidate in candidates) {
            currentCoroutineContext().ensureActive()
            when (withContext(Dispatchers.IO) { source.probe(candidate.locator) }) {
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

    /** The next look walks: what the feed said can't be followed further. */
    fun expireFeed(sourceId: Long) {
        db.scanRunQueries.feedRead(cursor = null, now = clock.millis(), sourceId = sourceId)
    }

    private fun knownAt(sourceId: Long, locator: String): KnownForSource? =
        db.sourceObjectQueries.knownAt(sourceId, locator).executeAsOneOrNull()?.let {
            KnownForSource(it.id, it.locator, it.name, it.parent_path, it.size, it.modified_at, it.missing_since)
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

    /**
     * The phone's files the user moved into Android's trash or back out ([move]). The store's feed would notice
     * only at the next walk, so the catalog follows at once: a trashed file is the user's own deletion, hidden as gone.
     */
    fun trashed(objectIds: Collection<Long>, move: TrashMove) {
        db.transaction {
            objectIds.chunked(IN_CHUNK).forEach {
                when (move) {
                    TrashMove.ToTrash -> db.sourceObjectQueries.markTrashed(clock.millis(), it)
                    TrashMove.Restore -> db.sourceObjectQueries.markRestored(it)
                }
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
                    .samePlaceCandidates(sourceId, entry.parentPath, entry.name, kind, entry.size, runId)
                    .executeAsList()
                    .singleOrNull()
                    ?.let { Taken(it.id, it.locator, it.missing_since) }
            } else {
                null
            }
        val sameTimes =
            if (samePlace == null && relocating) {
                db.sourceObjectQueries
                    .relocationCandidates(sourceId, kind, entry.size, modifiedAt, runId)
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
                    kind = kind,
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

private const val MAX_FEED_FOLDERS = 100

sealed interface FeedReport {
    /** @property removed some file left, which only [Scanner.sweepAbsent] or a walk can name. */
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

enum class ScanStatus(val dbValue: String) {
    Running("running"),
    Complete("complete"),
    Incomplete("incomplete"),
    Failed("failed"),
    Interrupted("interrupted"),
}
