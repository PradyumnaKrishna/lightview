// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.details

import `in`.onpy.lightview.engine.catalog.db.Asset_metadata
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.db.Pending
import `in`.onpy.lightview.engine.catalog.db.Processing_state
import `in`.onpy.lightview.engine.data.choices.UserData
import `in`.onpy.lightview.engine.data.db.LocalStorage
import `in`.onpy.lightview.engine.data.db.StorageFull
import `in`.onpy.lightview.engine.data.db.writing
import `in`.onpy.lightview.engine.data.identity.Fingerprint
import `in`.onpy.lightview.engine.data.kept.KeptStore
import `in`.onpy.lightview.engine.media.tags.GeoPoint
import `in`.onpy.lightview.engine.media.tags.MediaMetadata
import `in`.onpy.lightview.engine.media.tags.MediaRules
import `in`.onpy.lightview.engine.media.tags.RawTags
import `in`.onpy.lightview.engine.media.tags.TagReadResult
import `in`.onpy.lightview.engine.media.tags.TagReader
import `in`.onpy.lightview.engine.source.BlockFile
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.budget.DownloadBudget
import `in`.onpy.lightview.engine.work.Activity
import `in`.onpy.lightview.engine.work.Derivations
import `in`.onpy.lightview.engine.work.Stage
import `in`.onpy.lightview.engine.work.StageRunner
import `in`.onpy.lightview.engine.work.WorkAttempts
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Prefers a kept tag dump, and reads the original's headers only without a current one. Kept data
 * is written before catalog data, so a crash between them costs no re-download.
 * A file whose reads always stall fails as its own, so it is finally set aside instead of
 * holding up every pass.
 *
 * @param parallelReads a header read is mostly waiting on round trips, so a few at once fill the
 *   connection; Drive's per-user rate limit (about ten requests a second) caps the useful number.
 */
class MetadataProcessor(
    private val catalog: CatalogDatabase,
    private val kept: KeptStore,
    private val user: UserData,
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
    // The phone's own files are read where they are, so nothing of theirs is kept.
    private val keeps: Boolean = true,
) {
    private val runner = StageRunner(attempts, activity, storage, parallelReads, readDispatcher)

    /**
     * Only reads run on [readDispatcher]; everything else happens on the caller's coroutine in the
     * files' order, so outcomes are the same as one at a time.
     *
     * @param budget null reads without limit or count (tests).
     * @param leave content keys whose details come from Drive's app data instead.
     */
    suspend fun process(
        sourceId: Long,
        source: MediaSource,
        budget: DownloadBudget?,
        leave: Set<String> = emptySet(),
        keepGoing: suspend () -> Boolean = { true },
    ): ProcessReport {
        derivations.record(catalog)
        val report =
            runner.run(
                stage,
                // Files read in this run are deferred by their attempt, so a batch never repeats them.
                due = { due(sourceId, leave) },
                sourceOf = { source },
                budget = budget,
                keepGoing,
            )
        return ProcessReport(
            processed = report.results.size,
            readFromSource = report.results.count { it.readFromSource },
            unreadable = report.results.count { it.error != null },
            skipped = report.failed,
            stop = report.stop,
        )
    }

    /** Asks in growing pages, since items in [leave] stay due. */
    private fun due(sourceId: Long, leave: Set<String>): List<Pending> {
        var limit = batchSize
        while (true) {
            val rows = catalog.assetMetadataQueries.pending(sourceId, clock.millis(), limit).executeAsList()
            if (leave.isEmpty()) return rows
            val open = rows.filter { it.content_key !in leave }
            if (open.size >= batchSize || rows.size < limit) return open.take(batchSize.toInt())
            limit *= 4
        }
    }

    private val stage =
        object : Stage<Pending, Result> {
            override val attempts = WorkAttempts.Stage.Metadata
            override val activity = Activity.Stage.Details

            override fun about(item: Pending) = Stage.About(item.content_key, item.id, item.name)

            override fun plan(item: Pending): Stage.Plan<Result> = planOf(item)

            override fun record(batch: List<Pair<Pending, Result>>) = record(batch.map { it.second })

            override fun shown(result: Result) =
                if (result.error == null) {
                    Activity.Outcome.Done to null
                } else {
                    Activity.Outcome.Failed to Activity.Why.DetailsUnreadable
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

    private class TagRead(val tags: RawTags, val error: String?, val firstBlock: ByteArray, val embedded: ByteArray?)

    private fun planOf(item: Pending): Stage.Plan<Result> {
        // Kept stores are keyed by the file, never by the asset, so a rebuilt catalog
        // finds them again; the `asset_content` view owns the key rule.
        val contentKey = item.content_key
        val dump = kept.takeIf { keeps }?.dump(contentKey)?.takeIf(derivations::reuses)
        val fingerprint = dump?.let { kept.fingerprint(contentKey) }
        if (dump != null && fingerprint != null) {
            return Stage.Plan.Ready(
                derived(item, contentKey, RawTags.decode(dump.tags), dump.error, fingerprint, readFromSource = false),
            )
        }
        // Most headers sit in the first block; a read that needs more grows the reservation.
        return Stage.Plan.Read(minOf(item.size, BlockFile.BLOCK.toLong())) { source, _ ->
            val file = BlockFile(item.size) { source.open(item.locator) }
            val read = readTags(file, item.size)
            Stage.Fetched.Got { keep(item, file, read) }
        }
    }

    /** Touches no database, so reads can run side by side. Nothing is kept on a source failure. */
    private fun readTags(file: BlockFile, size: Long): TagRead =
        file.use {
            val first = if (size == 0L) ByteArray(0) else it.block(0)
            when (val read = TagReader.read(it, maxReadBytes)) {
                is TagReadResult.Read -> TagRead(read.tags, null, first, read.embedded)
                is TagReadResult.Unreadable -> TagRead(RawTags(emptyMap()), read.reason, first, null)
                is TagReadResult.SourceFailed -> throw read.failure
            }
        }

    /** On the runner's coroutine. */
    private fun keep(item: Pending, file: BlockFile, read: TagRead): Result {
        val fingerprint = Fingerprint.of(item.size, read.firstBlock)
        // One photo on the phone and in Drive shares a key, whichever was read first, so it is analysed once.
        val shared =
            kept.idFor(fingerprint)
                ?: catalog.assetMetadataQueries.phoneContentOf(fingerprint.hex).executeAsOneOrNull()
        val id =
            if (!keeps) {
                shared ?: item.content_key
            } else {
                kept.putRead(
                    shared ?: item.content_key,
                    fingerprint,
                    file.fetched.values.sumOf { it.size.toLong() },
                    derivations.extractor,
                    read.tags.encode(),
                    read.error,
                    read.embedded,
                )
            }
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
        val kind = item.kind
        val metadata = MediaRules.derive(tags, kind, Instant.ofEpochMilli(item.modified_at), deviceZone, zoneAt)
        return Result(item, contentKey, fingerprint, metadata, error, readFromSource)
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
                // Removed while its read was in flight: nothing left to record it on.
                if (!catalog.workQueries.assetExists(r.item.id).executeAsOne()) continue
                val m = r.metadata
                catalog.assetMetadataQueries.upsertMetadata(
                    Asset_metadata(
                        asset_id = r.item.id,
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
