// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.scan

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.db.KnownForSource
import `in`.onpy.lightview.engine.source.MediaKind
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.SourceEntry
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.WalkResult
import java.time.Clock
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/**
 * Brings the catalog in line with one source using mark and sweep.
 *
 * Every file seen is stamped with the run's generation. Only after a **complete**
 * walk are unseen files treated as moved or missing; absence from a partial
 * listing proves nothing, so an incomplete walk adds and updates but never hides.
 * Missing files are hidden, never deleted, so user data attached to their assets
 * survives until they return.
 *
 * Work is committed in batches, so a scan stopped part-way keeps what it
 * finished and the next scan continues from the catalog state.
 *
 * @param batchSize number of entries written per transaction.
 */
class Scanner(
    private val db: CatalogDatabase,
    private val clock: Clock = Clock.systemUTC(),
    private val newAssetId: () -> String = { UUID.randomUUID().toString() },
    private val batchSize: Int = 500,
) {
    /**
     * Scans [source], registered as library source [sourceId].
     *
     * Any earlier run of the same source still marked running is recorded as
     * interrupted first. The run is recorded in `scan_run` whatever happens.
     *
     * @return counts and outcome of this run. An unexpected failure is recorded and
     *   returned as [ScanStatus.Failed]; work already committed stands.
     * @throws CancellationException after recording the run as interrupted.
     */
    suspend fun scan(sourceId: Long, source: MediaSource): ScanReport {
        val runId =
            db.transactionWithResult {
                db.scanRunQueries.markAbandoned(now = millis(), sourceId = sourceId)
                db.scanRunQueries.start(sourceId, millis())
                db.scanRunQueries.lastInsertedId().executeAsOne()
            }
        val tally = Tally()
        return try {
            val result = walkAndRecord(sourceId, runId, source, tally)
            db.transaction {
                if (result is WalkResult.Complete) {
                    relinkMoves(sourceId, runId, tally)
                    tally.missing =
                        db.sourceObjectQueries.markMissing(now = millis(), sourceId = sourceId, scan = runId).value
                }
                createAssets(sourceId)
            }
            val incomplete = result as? WalkResult.Incomplete
            val status = if (incomplete == null) ScanStatus.Complete else ScanStatus.Incomplete
            val error = incomplete?.let { "${it.cause}: ${it.failedDirs.size} folder(s) unreadable" }
            finish(runId, status, tally, error, incomplete?.cause)
            report(runId, status, tally, incomplete?.failedDirs.orEmpty(), incomplete?.cause, error)
        } catch (e: CancellationException) {
            finish(runId, ScanStatus.Interrupted, tally, error = null)
            throw e
        } catch (e: Exception) {
            val error = "${e.javaClass.simpleName}: ${e.message}".take(500)
            finish(runId, ScanStatus.Failed, tally, error)
            report(runId, ScanStatus.Failed, tally, emptyList(), null, error)
        }
    }

    /** Walks [source], committing entries in batches; returns the walk's outcome. */
    private suspend fun walkAndRecord(sourceId: Long, runId: Long, source: MediaSource, tally: Tally): WalkResult {
        // Loaded once so the walk needs no per-file lookup query.
        val known =
            db.sourceObjectQueries
                .knownForSource(sourceId)
                .executeAsList()
                .associateBy { it.locator }
        val batch = ArrayList<Pair<SourceEntry, MediaKind>>(batchSize)

        fun flush() {
            try {
                db.transaction {
                    batch.forEach { (entry, kind) ->
                        record(sourceId, runId, entry, kind, known[entry.locator], tally)
                    }
                }
            } finally {
                batch.clear()
            }
        }
        val result =
            source.walk { entry ->
                val kind = MediaKind.fromName(entry.name)
                if (kind == null) {
                    tally.ignored++
                } else {
                    batch += entry to kind
                    if (batch.size >= batchSize) flush()
                }
            }
        flush()
        return result
    }

    private fun report(
        runId: Long,
        status: ScanStatus,
        tally: Tally,
        failedDirs: List<String>,
        cause: SourceError?,
        error: String?,
    ) = ScanReport(
        runId = runId,
        status = status,
        seen = tally.seen,
        added = tally.added - tally.moved,
        changed = tally.changed,
        moved = tally.moved,
        missing = tally.missing,
        reappeared = tally.reappeared,
        ignored = tally.ignored,
        failedDirs = failedDirs,
        cause = cause,
        error = error,
    )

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
    private fun relinkMoves(sourceId: Long, runId: Long, tally: Tally) {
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
            tally.moved++
        }
    }

    private fun createAssets(sourceId: Long) {
        val now = millis()
        for (obj in db.sourceObjectQueries.withoutAsset(sourceId).executeAsList()) {
            db.assetQueries.insert(newAssetId(), obj.id, obj.kind, obj.modified_at, now)
        }
    }

    private fun finish(runId: Long, status: ScanStatus, tally: Tally, error: String?, cause: SourceError? = null) {
        db.scanRunQueries.finish(
            status = status.dbValue,
            finishedAt = millis(),
            seen = tally.seen,
            added = tally.added - tally.moved,
            changed = tally.changed,
            moved = tally.moved,
            missing = tally.missing,
            reappeared = tally.reappeared,
            ignored = tally.ignored,
            error = error,
            cause = cause?.name,
            id = runId,
        )
    }

    private fun millis() = clock.millis()

    private class Tally {
        var seen = 0L
        var added = 0L
        var changed = 0L
        var moved = 0L
        var missing = 0L
        var reappeared = 0L
        var ignored = 0L
    }
}

/** Outcome of one [Scanner.scan]. Counts cover media files only, except [ignored]. */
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
    /** Why the walk was incomplete; null when complete or failed. */
    val cause: SourceError?,
    val error: String?,
)

enum class ScanStatus(val dbValue: String) {
    /** Still in progress; only ever read back from the catalog, never returned by [Scanner.scan]. */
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

private val MediaKind.dbValue: String
    get() =
        when (this) {
            MediaKind.Image -> "image"
            MediaKind.Video -> "video"
        }
