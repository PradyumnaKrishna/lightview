// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.metadata

import `in`.onpy.lightview.engine.budget.DownloadBudget
import `in`.onpy.lightview.engine.catalog.db.Asset_metadata
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.db.Pending
import `in`.onpy.lightview.engine.catalog.db.Processing_state
import `in`.onpy.lightview.engine.io.BlockFile
import `in`.onpy.lightview.engine.io.LocalStorage
import `in`.onpy.lightview.engine.io.StorageFull
import `in`.onpy.lightview.engine.io.writing
import `in`.onpy.lightview.engine.kept.KeptContent
import `in`.onpy.lightview.engine.kept.db.KeptDatabase
import `in`.onpy.lightview.engine.pipeline.Stage
import `in`.onpy.lightview.engine.pipeline.StageRunner
import `in`.onpy.lightview.engine.source.MediaKind
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.check
import `in`.onpy.lightview.engine.user.Fingerprint
import `in`.onpy.lightview.engine.user.UserData
import `in`.onpy.lightview.engine.work.Activity
import `in`.onpy.lightview.engine.work.Derivations
import `in`.onpy.lightview.engine.work.WorkAttempts
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Prefers a kept tag dump, then kept header blocks, and reads the original only when neither
 * will do. Kept data is written before catalog data, so a crash between them costs no re-download.
 * A file whose reads always stall fails as its own, so it is finally set aside instead of
 * holding up every pass.
 *
 * For each asset, in order of preference:
 * 1. a kept tag dump from the current extractor → apply [MediaRules] only (no reads);
 * 2. kept header blocks → re-parse locally, fetching only blocks a new extractor
 *    needs beyond them;
 * 3. the original → read headers through [source], keeping the blocks and dump.
 *
 * Newest files go first. Each item that may download first reserves its header
 * blocks in the [budget] and reads within that reservation (see [DownloadBudget]),
 * so reads side by side never overshoot it; an item that does not fit waits for the
 * reads in flight to settle, and the run stops when it still does not. Outcomes per
 * item:
 * - derived: metadata written;
 * - unreadable: recorded for this extractor version, falling back to the file time;
 *   blocks are kept, so a future extractor retries without downloading;
 * - a per-file source failure ([SourceError.perFile], e.g. deleted since the scan)
 *   while [MediaSource.check] says the source still answers: the failure is recorded
 *   in [WorkAttempts], which defers the file with a growing backoff and finally sets
 *   it aside; the run continues with other files;
 * - a source-wide failure, or a per-file one while the source does not answer: the
 *   run stops and the attempt is refunded, so nothing is recorded against the file;
 * - a read that receives nothing for the source's stall limit: a per-file
 *   failure like any other, so a file whose reads always stall is finally set aside
 *   instead of holding up every pass until the system stops it (which refunds it);
 * - a read the budget refused part-way: refunded, and the run stops for the day;
 * - local storage below its floor, or a write that found it full ([LocalStorage]):
 *   the run stops with [StopReason.LocalResource], and every attempt in progress is
 *   refunded, so the pause costs no item anything.
 *
 * Kept data is written before catalog data, so a crash between them costs no
 * re-download. Content already kept under another key (see [KeptContent]) is found by
 * its fingerprint after the header read, and the asset takes that key, so its master
 * is reused.
 *
 * Each processed asset also gets its [Fingerprint], from kept header block 0. When a
 * file's content changed in place (same locator, new size or time), the new content
 * inherits the user's choices: [UserData.carryOver] before the catalog commit, and
 * [UserData.releaseUnreferenced] for the old fingerprint after it.
 *
 * @param zoneAt the time zone at a GPS position (`Places.zoneAt`); the place table
 *   it reads is loaded only when a file with a position needs a zone.
 * @param maxReadBytes header bytes one file may cost (see [TagReader.read]).
 * @param activity reports each read, with its bytes as they arrive, for the app's
 *   Activity page.
 * @param attempts counts each read before it starts, so a file that keeps failing,
 *   or kills the process, waits and is finally set aside instead of being first on
 *   every pass.
 * @param parallelReads files whose headers are read at once. A header read is mostly
 *   waiting on round trips, so a few at once fill the connection; Drive's per-user
 *   rate limit (about ten requests a second, which rclone paces) caps the useful number.
 * @param readDispatcher where header reads run; they block on the network.
 */
class MetadataProcessor(
    private val catalog: CatalogDatabase,
    private val kept: KeptDatabase,
    private val user: UserData,
    /** The time zone at a position; see [MediaRules]. */
    private val zoneAt: (GeoPoint) -> ZoneId?,
    private val clock: Clock = Clock.systemUTC(),
    private val attempts: WorkAttempts = WorkAttempts(catalog, clock),
    private val activity: Activity = Activity(clock),
    private val deviceZone: ZoneId = ZoneId.systemDefault(),
    private val batchSize: Long = 50,
    private val maxReadBytes: Long = 16L * 1024 * 1024,
    private val derivations: Derivations = Derivations(),
    private val parallelReads: Int = 4,
    private val readDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val storage: LocalStorage = LocalStorage.Unchecked,
) {
    private val content = KeptContent(kept)

    private val runner = StageRunner(attempts, activity, storage, parallelReads, readDispatcher)

    /**
     * Processes pending assets of library source [sourceId] until none remain, the
     * budget runs out, the source fails, local storage runs low, or [shouldContinue]
     * returns false. A null [budget] reads without limit or count (tests).
     *
     * Up to [parallelReads] files are read at once on [readDispatcher]; everything
     * else (kept stores, catalog, budget checks) happens on the caller's coroutine,
     * in the files' order, so outcomes are the same as one at a time (see [StageRunner]).
     */
    suspend fun process(
        sourceId: Long,
        source: MediaSource,
        budget: DownloadBudget?,
        shouldContinue: suspend () -> Boolean = { true },
    ): ProcessReport {
        derivations.record(catalog)
        val report =
            runner.run(
                stage,
                // Files read in this run are deferred by their attempt, so a batch never repeats them.
                due = { catalog.assetMetadataQueries.pending(sourceId, clock.millis(), batchSize).executeAsList() },
                sourceOf = { source },
                budget = budget,
                keepGoing = shouldContinue,
            )
        return ProcessReport(
            processed = report.results.size,
            readFromSource = report.results.count { it.readFromSource },
            unreadable = report.results.count { it.error != null },
            skipped = report.failed,
            stop = report.stop,
        )
    }

    private val stage =
        object : Stage<Pending, Result> {
            override val attempts = WorkAttempts.Stage.Metadata
            override val activity = Activity.Stage.Details

            override fun about(item: Pending) = Stage.About(item.content_key, item.id, item.name)

            override fun plan(item: Pending): Stage.Plan<Result> = planOf(item)

            override fun record(batch: List<Pair<Pending, Result>>) = record(batch.map { it.second })

            override fun shown(result: Result) =
                (if (result.error == null) Activity.Outcome.Done else Activity.Outcome.Failed) to result.error
        }

    private class Result(
        val item: Pending,
        val contentKey: String,
        val fingerprint: Fingerprint,
        val metadata: MediaMetadata,
        val error: String?,
        val readFromSource: Boolean,
    )

    private class TagRead(val tags: RawTags, val error: String?, val firstBlock: ByteArray)

    private fun planOf(item: Pending): Stage.Plan<Result> {
        // Kept stores are keyed by the file, never by the asset, so a rebuilt catalog
        // finds them again; the `asset_content` view owns the key rule.
        val contentKey = item.content_key
        val dump = kept.keptQueries.dumpFor(contentKey).executeAsOneOrNull()
        // A current dump is reused only with its first block kept, for the fingerprint.
        val keptFirst =
            if (dump?.extractor_version ==
                derivations.extractor
            ) {
                keptFirstBlock(contentKey, item.size)
            } else {
                null
            }
        if (dump != null && keptFirst != null) {
            val fingerprint = Fingerprint.of(item.size, keptFirst)
            return Stage.Plan.Ready(
                derived(item, contentKey, RawTags.decode(dump.tags), dump.error, fingerprint, readFromSource = false),
            )
        }
        val cached =
            kept.keptQueries
                .blocksFor(contentKey)
                .executeAsList()
                .associate { it.block_index to it.data_ }
        // Even with kept blocks, a newer extractor may need more of the file. Most
        // headers sit in the first block; a read that needs more grows the reservation.
        val unkept = item.size - cached.values.sumOf { it.size.toLong() }
        return Stage.Plan.Read(minOf(unkept, BlockFile.BLOCK.toLong())) { source, work ->
            val file = BlockFile(item.size, cached) { source.open(item.locator).also { work.mark("open") } }
            val read = readTags(file, item.size)
            Stage.Fetched.Got { keep(item, file, work, read) }
        }
    }

    /** Touches no database, so reads can run side by side. Nothing is kept on a source failure. */
    private fun readTags(file: BlockFile, size: Long): TagRead =
        file.use {
            val (tags, error) =
                when (val read = TagReader.read(it, maxReadBytes)) {
                    is TagReadResult.Read -> read.tags to null
                    is TagReadResult.Unreadable -> RawTags(emptyMap()) to read.reason
                    is TagReadResult.SourceFailed -> throw read.failure
                }
            TagRead(tags, error, if (size == 0L) ByteArray(0) else it.block(0))
        }

    /** Keeps what [file] fetched, then derives; on the runner's coroutine. */
    private fun keep(item: Pending, file: BlockFile, work: Activity.Work, read: TagRead): Result {
        work.mark("read")
        val fingerprint = Fingerprint.of(item.size, read.firstBlock)
        // The same content may be kept under another key (moved while the catalog
        // was rebuilt, or listed through another backend): keep this read with it,
        // so its master is found and not downloaded again.
        val id = content.idFor(fingerprint) ?: item.content_key
        keep(id, file, read.tags, read.error)
        content.register(id, fingerprint)
        return derived(item, id, read.tags, read.error, fingerprint, readFromSource = file.fetched.isNotEmpty())
    }

    private fun derived(
        item: Pending,
        contentKey: String,
        tags: RawTags,
        error: String?,
        fingerprint: Fingerprint,
        readFromSource: Boolean,
    ): Result {
        val kind = MediaKind.fromDb(item.kind)
        val metadata = MediaRules.derive(tags, kind, Instant.ofEpochMilli(item.modified_at), deviceZone, zoneAt)
        return Result(item, contentKey, fingerprint, metadata, error, readFromSource)
    }

    /** Kept block 0 for content of [size], or null when it is not kept. */
    private fun keptFirstBlock(contentKey: String, size: Long): ByteArray? =
        if (size == 0L) {
            ByteArray(0)
        } else {
            kept.keptQueries
                .blocksBetween(contentKey, 0, 0)
                .executeAsOneOrNull()
                ?.data_
        }

    private fun keep(contentKey: String, file: BlockFile, tags: RawTags, error: String?) {
        val bytesRead = file.fetched.values.sumOf { it.size.toLong() }
        kept.writing {
            file.fetched.forEach { (index, data) -> kept.keptQueries.putBlock(contentKey, index, data) }
            kept.keptQueries.putDump(contentKey, derivations.extractor, tags.encode(), bytesRead, error)
        }
    }

    private fun record(results: List<Result>) {
        val now = clock.millis()
        // Content changed in place: carry the user's choices before the commit
        // replaces the old fingerprint, release them after (see UserData).
        val replaced =
            results.mapNotNull { r ->
                r.item.previous_fingerprint
                    ?.let(::Fingerprint)
                    ?.takeIf { it != r.fingerprint }
                    ?.also { user.carryOver(it, r.fingerprint) }
            }
        catalog.writing {
            for (r in results) {
                val m = r.metadata
                catalog.assetMetadataQueries.upsertMetadata(
                    Asset_metadata(
                        asset_id = r.item.id,
                        date_time_original = m.dateTimeOriginal.toEpochMilli(),
                        utc_offset_minutes = m.utcOffsetMinutes?.toLong(),
                        date_source = m.dateSource,
                        width = m.width?.toLong(),
                        height = m.height?.toLong(),
                        orientation = m.orientation?.toLong(),
                        duration_ms = m.durationMs,
                        make = m.make,
                        model = m.model,
                        lens = m.lens,
                        iso = m.iso?.toLong(),
                        f_number = m.fNumber,
                        exposure_time = m.exposureTime,
                        focal_length = m.focalLength,
                        latitude = m.latitude,
                        longitude = m.longitude,
                        rating = m.rating?.toLong(),
                        description = m.description,
                        live_photo_id = m.livePhotoId,
                        burst_id = m.burstId,
                        motion_video_length = m.motionVideoLength,
                        mime_type = m.mimeType,
                    ),
                )
                catalog.assetMetadataQueries.setLocalDateTime(
                    m.localDateTime.toInstant(ZoneOffset.UTC).toEpochMilli(),
                    r.item.id,
                )
                attempts.finish(WorkAttempts.Stage.Metadata, r.item.content_key, r.item.id)
                catalog.assetMetadataQueries.upsertState(
                    Processing_state(
                        asset_id = r.item.id,
                        content_key = r.contentKey,
                        content_size = r.item.size,
                        content_modified_at = r.item.modified_at,
                        extractor_version = derivations.extractor,
                        rules_version = derivations.rules,
                        error = r.error,
                        updated_at = now,
                        fingerprint = r.fingerprint.hex,
                    ),
                )
            }
        }
        user.releaseUnreferenced(replaced)
    }
}

data class ProcessReport(
    val processed: Int = 0,
    val readFromSource: Int = 0,
    val unreadable: Int = 0,
    val skipped: Int = 0,
    val stop: StopReason = StopReason.Done,
)

sealed interface StopReason {
    data object Done : StopReason

    data object BudgetSpent : StopReason

    data object TimeUp : StopReason

    data class SourceUnavailable(val error: SourceError) : StopReason

    /** No item was charged for it. */
    data class LocalResource(val cause: StorageFull) : StopReason
}
