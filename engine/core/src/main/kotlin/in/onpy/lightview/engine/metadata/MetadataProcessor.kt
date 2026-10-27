// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.metadata

import `in`.onpy.lightview.engine.budget.DownloadBudget
import `in`.onpy.lightview.engine.catalog.db.Asset_metadata
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.db.Pending
import `in`.onpy.lightview.engine.catalog.db.Processing_state
import `in`.onpy.lightview.engine.kept.CachingSourceFile
import `in`.onpy.lightview.engine.kept.db.KeptDatabase
import `in`.onpy.lightview.engine.source.MediaKind
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.user.Fingerprint
import `in`.onpy.lightview.engine.user.UserData
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.time.Clock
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
 * Newest files go first. Before each item that may download, the [budget] is
 * checked; an item in progress always finishes. Outcomes per item:
 * - derived: metadata written;
 * - unreadable: recorded for this extractor version, falling back to the file time;
 *   blocks are kept, so a future extractor retries without downloading;
 * - a per-file source failure ([SourceError.perFile], e.g. deleted since the scan):
 *   skipped and left pending; the run continues with other files;
 * - a source-wide failure: the run stops, nothing recorded for the item.
 *
 * Kept data is written before catalog data, so a crash between them costs no
 * re-download.
 *
 * Each processed asset also gets its [Fingerprint], from kept header block 0. When a
 * file's content changed in place (same locator, new size or time), the new content
 * inherits the user's choices: [UserData.carryOver] before the catalog commit, and
 * [UserData.releaseUnreferenced] for the old fingerprint after it.
 *
 * @param zoneAt the time zone at a GPS position (`Places.zoneAt`); the place table
 *   it reads is loaded only when a file with a position needs a zone.
 * @param maxReadBytes header bytes one file may cost (see [TagReader.read]).
 * @param maxConsecutiveFileFailures per-file failures in a row taken as the source
 *   failing as a whole, so a dropped connection does not cycle through every file.
 */
class MetadataProcessor(
    private val catalog: CatalogDatabase,
    private val kept: KeptDatabase,
    private val user: UserData,
    /** The time zone at a position; see [MediaRules]. */
    private val zoneAt: (GeoPoint) -> ZoneId?,
    private val clock: Clock = Clock.systemUTC(),
    private val deviceZone: ZoneId = ZoneId.systemDefault(),
    private val batchSize: Long = 50,
    private val maxReadBytes: Long = 16L * 1024 * 1024,
    private val maxConsecutiveFileFailures: Int = 5,
    private val extractorVersion: Long = TagReader.EXTRACTOR_VERSION,
    private val rulesVersion: Long = MediaRules.RULES_VERSION,
) {
    /**
     * Processes pending assets of library source [sourceId] until none remain, the
     * budget runs out, the source fails, or [shouldContinue] returns false.
     */
    suspend fun process(
        sourceId: Long,
        source: MediaSource,
        budget: DownloadBudget?,
        shouldContinue: () -> Boolean = { true },
    ): ProcessReport {
        var report = ProcessReport()
        val skipped = mutableSetOf<String>()
        var failuresInARow = 0
        while (true) {
            val batch =
                catalog.assetMetadataQueries
                    .pending(sourceId, extractorVersion, rulesVersion, batchSize + skipped.size)
                    .executeAsList()
                    .filterNot { it.id in skipped }
            if (batch.isEmpty()) return report.copy(stop = StopReason.Done)
            val results = mutableListOf<Result>()
            for (item in batch) {
                currentCoroutineContext().ensureActive()
                if (!shouldContinue()) return report.saved(results).copy(stop = StopReason.TimeUp)
                when (val outcome = processOne(item, source, budget)) {
                    is Outcome.Derived -> {
                        results += outcome.result
                        failuresInARow = 0
                    }

                    Outcome.Deferred -> {
                        return report.saved(results).copy(stop = StopReason.BudgetSpent)
                    }

                    is Outcome.SourceFailed -> {
                        val error = outcome.error
                        if (!error.perFile || ++failuresInARow >= maxConsecutiveFileFailures) {
                            return report.saved(results).copy(stop = StopReason.SourceUnavailable(error))
                        }
                        skipped += item.id
                        report = report.copy(skipped = report.skipped + 1)
                    }
                }
            }
            report = report.saved(results)
        }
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

        /** Would need a download, but today's budget is spent. */
        data object Deferred : Outcome

        class SourceFailed(val error: SourceError) : Outcome
    }

    private fun processOne(item: Pending, source: MediaSource, budget: DownloadBudget?): Outcome {
        // Kept stores are keyed by the file, never by the asset, so a rebuilt catalog
        // finds them again; the `asset_content` view owns the key rule.
        val contentKey = item.content_key
        val kind = MediaKind.fromDb(item.kind)

        val dump = kept.keptQueries.dumpFor(contentKey).executeAsOneOrNull()
        // A current dump is reused only with its first block kept, for the fingerprint.
        val keptFirst = if (dump?.extractor_version == extractorVersion) keptFirstBlock(contentKey, item.size) else null
        val firstBlock: ByteArray
        val (tags, error, readFromSource) =
            if (dump != null && keptFirst != null) {
                firstBlock = keptFirst
                Triple(RawTags.decode(dump.tags), dump.error, false)
            } else {
                // Even with kept blocks, a newer extractor may need more of the file.
                if (budget != null && !budget.hasRoomForAnotherItem()) return Outcome.Deferred
                val cached =
                    kept.keptQueries.blocksFor(contentKey).executeAsList().associate {
                        it.block_index to
                            it.data_
                    }
                val file = CachingSourceFile(item.size, cached) { source.open(item.locator) }
                val (tags, error) =
                    file.use {
                        val (tags, error) =
                            when (val read = TagReader.read(it, maxReadBytes)) {
                                is TagReadResult.Read -> read.tags to null

                                is TagReadResult.Unreadable -> RawTags(emptyMap()) to read.reason

                                // Nothing is kept: the blocks fetched so far may be incomplete.
                                is TagReadResult.SourceFailed -> return Outcome.SourceFailed(read.failure.error)
                            }
                        firstBlock =
                            try {
                                // Read with the headers already, except for some unreadable files.
                                if (item.size == 0L) ByteArray(0) else it.block(0)
                            } catch (e: SourceException) {
                                return Outcome.SourceFailed(e.error)
                            }
                        tags to error
                    }
                keep(contentKey, file, tags, error)
                Triple(tags, error, file.fetched.isNotEmpty())
            }
        val metadata = MediaRules.derive(tags, kind, Instant.ofEpochMilli(item.modified_at), deviceZone, zoneAt)
        val fingerprint = Fingerprint.of(item.size, firstBlock)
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
        kept.transaction {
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
        catalog.transaction {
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
    /** Items left pending after a per-file source failure, e.g. deleted since the scan. */
    val skipped: Int = 0,
    val stop: StopReason = StopReason.Done,
)

sealed interface StopReason {
    data object Done : StopReason

    data object BudgetSpent : StopReason

    data object TimeUp : StopReason

    data class SourceUnavailable(val error: SourceError) : StopReason
}
