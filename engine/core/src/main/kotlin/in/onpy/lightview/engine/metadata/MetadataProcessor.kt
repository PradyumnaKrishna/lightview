// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.metadata

import `in`.onpy.lightview.engine.budget.DownloadBudget
import `in`.onpy.lightview.engine.catalog.db.Asset_metadata
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.db.Pending
import `in`.onpy.lightview.engine.catalog.db.Processing_state
import `in`.onpy.lightview.engine.io.SourceInputStream
import `in`.onpy.lightview.engine.kept.CachingSourceFile
import `in`.onpy.lightview.engine.kept.db.KeptDatabase
import `in`.onpy.lightview.engine.source.MediaKind
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.SourceException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException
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
 * checked; an item in progress always finishes. A source failure stops the run
 * without recording anything for that item, so it is retried next time; a file
 * the extractor cannot parse is recorded as unreadable for this extractor
 * version (its blocks are kept, so a future extractor retries without downloading).
 *
 * @param readLimit cap on bytes read from one file, bounding unusual files such as
 *   JPEGs with large embedded XMP.
 */
class MetadataProcessor(
    private val catalog: CatalogDatabase,
    private val kept: KeptDatabase,
    private val clock: Clock = Clock.systemUTC(),
    private val deviceZone: ZoneId = ZoneId.systemDefault(),
    private val batchSize: Long = 50,
    private val readLimit: Long = 16L * 1024 * 1024,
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
        while (true) {
            val batch =
                catalog.assetMetadataQueries
                    .pending(sourceId, extractorVersion, rulesVersion, batchSize)
                    .executeAsList()
            if (batch.isEmpty()) return report.copy(stop = StopReason.Done)
            val results = mutableListOf<Result>()
            for (item in batch) {
                currentCoroutineContext().ensureActive()
                if (!shouldContinue()) return report.saved(results).copy(stop = StopReason.TimeUp)
                val result =
                    try {
                        processOne(item, source, budget)
                    } catch (e: SourceException) {
                        return report.saved(results).copy(stop = StopReason.SourceUnavailable, error = e.message)
                    } catch (e: IOException) {
                        return report.saved(results).copy(stop = StopReason.SourceUnavailable, error = e.message)
                    } ?: return report.saved(results).copy(stop = StopReason.BudgetSpent)
                results += result
            }
            report = report.saved(results)
        }
    }

    private class Result(
        val item: Pending,
        val contentKey: String,
        val metadata: MediaMetadata,
        val error: String?,
        val readFromSource: Boolean,
    )

    /** Returns null when the item would need a download but the budget is spent. */
    private fun processOne(item: Pending, source: MediaSource, budget: DownloadBudget?): Result? {
        // Kept stores are keyed by the file, not the asset, so a rebuilt catalog finds
        // them again. A file processed before and since moved keeps its original key.
        val sameContent = item.content_size == item.size && item.content_modified_at == item.modified_at
        val contentKey = item.content_key?.takeIf { sameContent } ?: "${item.locator}|${item.size}|${item.modified_at}"
        if (sameContent &&
            item.content_key != null
        ) {
            item.content_key
        } else {
            "${item.id}/${item.size}/${item.modified_at}"
        }
        val kind = if (item.kind == "video") MediaKind.Video else MediaKind.Image

        val dump = kept.keptQueries.dumpFor(contentKey).executeAsOneOrNull()
        val (tags, error, readFromSource) =
            if (dump != null && dump.extractor_version == extractorVersion) {
                Triple(RawTags.decode(dump.tags), dump.error, false)
            } else {
                val cached =
                    kept.keptQueries.blocksFor(contentKey).executeAsList().associate {
                        it.block_index to
                            it.data_
                    }
                if (cached.isEmpty() && budget != null && !budget.hasRoomForAnotherItem()) return null
                extract(contentKey, item, cached, source)
            }
        val metadata = MediaRules.derive(tags, kind, Instant.ofEpochMilli(item.modified_at), deviceZone)
        return Result(item, contentKey, metadata, error, readFromSource)
    }

    /** Parses the file through the block cache and keeps the blocks and dump. */
    private fun extract(
        contentKey: String,
        item: Pending,
        cached: Map<Long, ByteArray>,
        source: MediaSource,
    ): Triple<RawTags, String?, Boolean> {
        val file = CachingSourceFile(item.size, cached) { source.open(item.locator) }
        val streams = mutableListOf<SourceInputStream>()
        val (tags, error) =
            file.use {
                val parsed =
                    runCatching {
                        TagReader.read({ SourceInputStream(file, readLimit).also(streams::add) }, item.size)
                    }
                // A read failure can surface as a parse error or as quietly truncated tags.
                streams.firstNotNullOfOrNull { it.failure }?.let { throw it }
                parsed.fold(
                    onSuccess = { it to null },
                    onFailure = { RawTags(emptyMap()) to "${it.javaClass.simpleName}: ${it.message}".take(500) },
                )
            }
        val bytesRead = file.fetched.values.sumOf { it.size.toLong() }
        kept.transaction {
            file.fetched.forEach { (index, data) -> kept.keptQueries.putBlock(contentKey, index, data) }
            kept.keptQueries.putDump(contentKey, extractorVersion, tags.encode(), bytesRead, error)
        }
        return Triple(tags, error, file.fetched.isNotEmpty())
    }

    private fun ProcessReport.saved(results: List<Result>): ProcessReport {
        if (results.isEmpty()) return this
        val now = clock.millis()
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
                    ),
                )
            }
        }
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
    val stop: StopReason = StopReason.Done,
    val error: String? = null,
)

enum class StopReason { Done, BudgetSpent, SourceUnavailable, TimeUp }
