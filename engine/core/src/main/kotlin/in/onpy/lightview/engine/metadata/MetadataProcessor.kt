// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.metadata

import `in`.onpy.lightview.engine.budget.DownloadBudget
import `in`.onpy.lightview.engine.budget.Reservation
import `in`.onpy.lightview.engine.catalog.db.Asset_metadata
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.db.Pending
import `in`.onpy.lightview.engine.catalog.db.Processing_state
import `in`.onpy.lightview.engine.io.LocalStorage
import `in`.onpy.lightview.engine.io.StorageFull
import `in`.onpy.lightview.engine.io.counting
import `in`.onpy.lightview.engine.io.writing
import `in`.onpy.lightview.engine.kept.CachingSourceFile
import `in`.onpy.lightview.engine.kept.KeptContent
import `in`.onpy.lightview.engine.kept.db.KeptDatabase
import `in`.onpy.lightview.engine.source.MediaKind
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.check
import `in`.onpy.lightview.engine.user.Fingerprint
import `in`.onpy.lightview.engine.user.UserData
import `in`.onpy.lightview.engine.work.Activity
import `in`.onpy.lightview.engine.work.WorkAttempts
import `in`.onpy.lightview.engine.work.WorkTargets
import `in`.onpy.lightview.engine.work.nameOf
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.cancellation.CancellationException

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
 * - a read that receives nothing for [stallLimit]: closed, and then a per-file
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
 * @param stallLimit how long a header read may go without receiving data before it
 *   is ended as failed; well inside a pass, so a stalled read cannot outlast it.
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
    private val extractorVersion: Long = TagReader.EXTRACTOR_VERSION,
    private val rulesVersion: Long = MediaRules.RULES_VERSION,
    private val parallelReads: Int = 4,
    private val readDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val storage: LocalStorage = LocalStorage.Unchecked,
    private val stallLimit: Duration = Duration.ofSeconds(60),
) {
    private val content = KeptContent(kept)

    /**
     * Processes pending assets of library source [sourceId] until none remain, the
     * budget runs out, the source fails, local storage runs low, or [shouldContinue]
     * returns false. A null [budget] reads without limit or count (tests).
     *
     * Up to [parallelReads] files are read at once on [readDispatcher]; everything
     * else (kept stores, catalog, budget checks) happens on the caller's coroutine,
     * in the files' order, so outcomes are the same as one at a time. A stop lets the
     * reads in flight finish and keeps what they read.
     */
    suspend fun process(
        sourceId: Long,
        source: MediaSource,
        budget: DownloadBudget?,
        shouldContinue: suspend () -> Boolean = { true },
    ): ProcessReport {
        WorkTargets.metadata(catalog, extractorVersion, rulesVersion)
        var report = ProcessReport()
        while (true) {
            // Files read in this run are deferred by their attempt, so a batch never repeats them.
            val batch =
                catalog.assetMetadataQueries
                    .pending(sourceId, clock.millis(), batchSize)
                    .executeAsList()
            if (batch.isEmpty()) return report.copy(stop = StopReason.Done)
            val results = mutableListOf<Result>()
            var stop: StopReason? = null
            coroutineScope {
                val inFlight = ArrayDeque<Pair<Pending, Step>>()

                // Records the oldest item in flight; after a stop, only what was read is kept.
                suspend fun settleOldest() {
                    val (item, step) = inFlight.first()
                    val outcome =
                        when (step) {
                            is Step.Done -> {
                                step.outcome
                            }

                            is Step.Reading -> {
                                finish(item, step).also { it.finishing(step.work) }
                            }
                        }
                    inFlight.removeFirst()
                    when (outcome) {
                        is Outcome.Derived -> {
                            results += outcome.result
                        }

                        Outcome.OverBudget -> {
                            attempts.refund(WorkAttempts.Stage.Metadata, item.content_key)
                            stop = stop ?: StopReason.BudgetSpent
                        }

                        is Outcome.SourceFailed -> {
                            val sourceDown = if (stop == null) blame(item, outcome, source) else outcome.error
                            if (sourceDown != null) {
                                attempts.refund(WorkAttempts.Stage.Metadata, item.content_key)
                                stop = stop ?: StopReason.SourceUnavailable(sourceDown)
                            } else {
                                report = report.copy(skipped = report.skipped + 1)
                            }
                        }
                    }
                }

                // Refunds the reads in flight, which say nothing about their files.
                fun refundInFlight(outcome: Activity.Outcome) {
                    for ((item, step) in inFlight) {
                        if (step is Step.Reading) {
                            attempts.refund(WorkAttempts.Stage.Metadata, item.content_key)
                            step.work.finish(outcome)
                        }
                    }
                }

                try {
                    for (item in batch) {
                        currentCoroutineContext().ensureActive()
                        if (!shouldContinue()) {
                            stop = StopReason.TimeUp
                            break
                        }
                        storage.check()?.let { stop = StopReason.LocalResource(it) }
                        if (inFlight.size >= parallelReads) settleOldest()
                        if (stop != null) break
                        var step = start(item, source, budget)
                        // Out of budget beside the reads in flight: they may settle below their reservations.
                        while (step == null && inFlight.isNotEmpty() && stop == null) {
                            settleOldest()
                            step = start(item, source, budget)
                        }
                        if (stop != null) break
                        if (step == null) {
                            stop = StopReason.BudgetSpent
                            break
                        }
                        inFlight += item to step
                    }
                    while (inFlight.isNotEmpty()) settleOldest()
                } catch (e: CancellationException) {
                    // Stopped part-way. Any other exception is a crash, and stays counted
                    // against the file in flight.
                    refundInFlight(Activity.Outcome.Stopped)
                    throw e
                } catch (e: Exception) {
                    val full = LocalStorage.fullIn(e) ?: throw e
                    // The item being settled is still in flight, so it is refunded too.
                    refundInFlight(Activity.Outcome.Stopped)
                    stop = StopReason.LocalResource(full)
                } finally {
                    for ((_, step) in inFlight) (step as? Step.Reading)?.reservation?.settle()
                }
            }
            report =
                try {
                    report.saved(results)
                } catch (e: Exception) {
                    val full = LocalStorage.fullIn(e) ?: throw e
                    // Their kept data is written; the next pass derives them from it.
                    results.forEach { attempts.refund(WorkAttempts.Stage.Metadata, it.item.content_key) }
                    stop = stop.takeIf { it is StopReason.LocalResource } ?: StopReason.LocalResource(full)
                    report
                }
            stop?.let { return report.copy(stop = it) }
        }
    }

    /** Ends [work] with this outcome; an unparseable file counts as failed. */
    private fun Outcome.finishing(work: Activity.Work) =
        when (this) {
            is Outcome.SourceFailed -> {
                work.finish(Activity.Outcome.Failed, detail ?: error.name)
            }

            is Outcome.Derived -> {
                work.finish(
                    if (result.error == null) Activity.Outcome.Done else Activity.Outcome.Failed,
                    result.error,
                )
            }

            Outcome.OverBudget -> {
                work.finish(Activity.Outcome.Stopped, "Today's download limit is reached")
            }
        }

    /**
     * Decides whether a source failure is [item]'s own: a per-file error while the
     * source still answers [MediaSource.check] is recorded against the file, which then
     * waits out its backoff. Returns the source's error when the source is at fault.
     */
    private suspend fun blame(item: Pending, failure: Outcome.SourceFailed, source: MediaSource): SourceError? {
        if (!failure.error.perFile) return failure.error
        withContext(readDispatcher) { source.check() }?.let { return it }
        attempts.fail(WorkAttempts.Stage.Metadata, item.content_key, failure.error, failure.detail)
        return null
    }

    private class Result(
        val item: Pending,
        val contentKey: String,
        val fingerprint: Fingerprint,
        val metadata: MediaMetadata,
        val error: String?,
        val readFromSource: Boolean,
    )

    private sealed interface Outcome {
        class Derived(val result: Result) : Outcome

        class SourceFailed(val error: SourceError, val detail: String?) : Outcome

        /** The budget refused a read part-way; it says nothing about the file. */
        data object OverBudget : Outcome
    }

    /** One item between [start] and [finish]. */
    private sealed interface Step {
        /** Derived from kept data alone. */
        class Done(val outcome: Outcome) : Step

        /**
         * Headers being read into [file], which collects the blocks it fetches, within
         * [reservation] (null without a budget). [lastData] is when the read last
         * received bytes, or started ([System.nanoTime]).
         */
        class Reading(
            val file: CachingSourceFile,
            val work: Activity.Work,
            val reservation: Reservation?,
            val lastData: AtomicLong,
            val read: Deferred<TagRead>,
        ) : Step
    }

    /** What reading an item's headers gave, before anything is kept. */
    private sealed interface TagRead {
        class Read(val tags: RawTags, val error: String?, val firstBlock: ByteArray) : TagRead

        class Failed(val error: SourceError, val detail: String?) : TagRead
    }

    /**
     * Derives [item] from kept data, or starts reading its headers on [readDispatcher].
     * Null when it needs a download and its first block does not fit in today's budget.
     */
    private fun CoroutineScope.start(item: Pending, source: MediaSource, budget: DownloadBudget?): Step? {
        // Kept stores are keyed by the file, never by the asset, so a rebuilt catalog
        // finds them again; the `asset_content` view owns the key rule.
        val contentKey = item.content_key
        val dump = kept.keptQueries.dumpFor(contentKey).executeAsOneOrNull()
        // A current dump is reused only with its first block kept, for the fingerprint.
        val keptFirst = if (dump?.extractor_version == extractorVersion) keptFirstBlock(contentKey, item.size) else null
        if (dump != null && keptFirst != null) {
            val fingerprint = Fingerprint.of(item.size, keptFirst)
            return Step.Done(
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
        val reservation =
            budget?.let {
                it.reserve(minOf(unkept, CachingSourceFile.BLOCK_SIZE.toLong()).coerceAtLeast(0))
                    ?: return null
            }
        try {
            attempts.begin(WorkAttempts.Stage.Metadata, item.content_key, item.id)
        } catch (e: Exception) {
            // A full catalog, say: nothing was read, so nothing is counted.
            reservation?.settle()
            throw e
        }
        val work = activity.start(Activity.Stage.Details, item.id, nameOf(item.locator))
        val lastData = AtomicLong(System.nanoTime())
        val file =
            CachingSourceFile(item.size, cached) {
                val original = source.open(item.locator)
                (reservation?.meter(original) ?: original)
                    .counting {
                        lastData.set(System.nanoTime())
                        work.read(it)
                    }.also { work.mark("open") }
            }
        return Step.Reading(file, work, reservation, lastData, async(readDispatcher) { readTags(file, item.size) })
    }

    /** Reads headers only; touches no database, so reads can run side by side. */
    private fun readTags(file: CachingSourceFile, size: Long): TagRead =
        file.use {
            val (tags, error) =
                when (val read = TagReader.read(it, maxReadBytes)) {
                    is TagReadResult.Read -> read.tags to null

                    is TagReadResult.Unreadable -> RawTags(emptyMap()) to read.reason

                    // Nothing is kept: the blocks fetched so far may be incomplete.
                    is TagReadResult.SourceFailed -> return TagRead.Failed(read.failure.error, read.failure.message)
                }
            val firstBlock =
                try {
                    // Read with the headers already, except for some unreadable files.
                    if (size == 0L) ByteArray(0) else it.block(0)
                } catch (e: SourceException) {
                    return TagRead.Failed(e.error, e.message)
                }
            TagRead.Read(tags, error, firstBlock)
        }

    /**
     * Keeps what [step] fetched, then derives; on the caller's coroutine. Settles its
     * reservation first: whatever the outcome, the bytes it read were downloaded.
     */
    private suspend fun finish(item: Pending, step: Step.Reading): Outcome {
        val read = awaitRead(step)
        val reservation = step.reservation
        reservation?.settle()
        // Blocks fetched before the refusal are dropped with the rest: the item is read again.
        if (reservation?.refused == true) return Outcome.OverBudget
        return finish(item, step.file, step.work, read)
    }

    /**
     * The read's result, or a failure once it has received nothing for [stallLimit]:
     * then it is closed, which ends a read blocked on the network, and waited for, so
     * nothing still reads into its blocks.
     */
    private suspend fun awaitRead(step: Step.Reading): TagRead {
        val limit = stallLimit.toNanos()
        while (true) {
            val left = limit - (System.nanoTime() - step.lastData.get())
            if (left <= 0) break
            withTimeoutOrNull((left + 999_999) / 1_000_000) { step.read.await() }?.let { return it }
        }
        step.file.close()
        step.read.join()
        return TagRead.Failed(SourceError.ReadFailed, "Received nothing for ${stallLimit.toSeconds()} s")
    }

    private fun finish(item: Pending, file: CachingSourceFile, work: Activity.Work, read: TagRead): Outcome =
        when (read) {
            is TagRead.Failed -> {
                Outcome.SourceFailed(read.error, read.detail)
            }

            is TagRead.Read -> {
                work.mark("read")
                val fingerprint = Fingerprint.of(item.size, read.firstBlock)
                // The same content may be kept under another key (moved while the catalog
                // was rebuilt, or listed through another backend): keep this read with it,
                // so its master is found and not downloaded again.
                val id = content.idFor(fingerprint) ?: item.content_key
                keep(id, file, read.tags, read.error)
                content.register(id, fingerprint)
                derived(item, id, read.tags, read.error, fingerprint, readFromSource = file.fetched.isNotEmpty())
            }
        }

    private fun derived(
        item: Pending,
        contentKey: String,
        tags: RawTags,
        error: String?,
        fingerprint: Fingerprint,
        readFromSource: Boolean,
    ): Outcome.Derived {
        val kind = MediaKind.fromDb(item.kind)
        val metadata = MediaRules.derive(tags, kind, Instant.ofEpochMilli(item.modified_at), deviceZone, zoneAt)
        return Outcome.Derived(Result(item, contentKey, fingerprint, metadata, error, readFromSource))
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

    private fun keep(contentKey: String, file: CachingSourceFile, tags: RawTags, error: String?) {
        val bytesRead = file.fetched.values.sumOf { it.size.toLong() }
        kept.writing {
            file.fetched.forEach { (index, data) -> kept.keptQueries.putBlock(contentKey, index, data) }
            kept.keptQueries.putDump(contentKey, extractorVersion, tags.encode(), bytesRead, error)
        }
    }

    private fun ProcessReport.saved(results: List<Result>): ProcessReport {
        if (results.isEmpty()) return this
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
                attempts.finish(WorkAttempts.Stage.Metadata, r.item.content_key)
                catalog.assetMetadataQueries.upsertState(
                    Processing_state(
                        asset_id = r.item.id,
                        content_key = r.contentKey,
                        content_size = r.item.size,
                        content_modified_at = r.item.modified_at,
                        extractor_version = extractorVersion,
                        rules_version = rulesVersion,
                        error = r.error,
                        updated_at = now,
                        fingerprint = r.fingerprint.hex,
                    ),
                )
            }
        }
        user.releaseUnreferenced(replaced)
        return copy(
            processed = processed + results.size,
            readFromSource = readFromSource + results.count { it.readFromSource },
            unreadable = unreadable + results.count { it.error != null },
        )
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
