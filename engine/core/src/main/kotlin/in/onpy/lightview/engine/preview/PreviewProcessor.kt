// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.preview

import `in`.onpy.lightview.engine.budget.DownloadBudget
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.io.CRYPT_BLOCK_SIZE
import `in`.onpy.lightview.engine.kept.db.KeptDatabase
import `in`.onpy.lightview.engine.kept.db.Master
import `in`.onpy.lightview.engine.metadata.RawTags
import `in`.onpy.lightview.engine.metadata.StopReason
import `in`.onpy.lightview.engine.source.MediaKind
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.SourceFile
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.nio.ByteBuffer
import java.time.Clock

/**
 * Masters are kept (file, then `kept.db` row) before the catalog records them, so a crash in
 * between costs no download: the next pass only mirrors the kept master.
 *
 * - [deriveThumbnails] is local: from a kept master, else from the embedded preview in
 *   kept header blocks. It has no source, so it cannot download.
 * - [fetchMasters] and [fetchMastersFor] read originals within the daily budget.
 * - [openMaster] is a user read: counted by the caller's metered source, never blocked.
 *
 * Masters are kept (file, then `kept.db` row) before the catalog's `preview_state`
 * records them, so a crash in between costs no download: the next pass finds the kept
 * master and only mirrors it. A source failure records nothing for its item.
 *
 * One instance per engine: fetches are serialised, so the worker, on-screen requests
 * and the viewer never download the same original twice at once.
 *
 * @param maxConsecutiveFileFailures per-file failures in a row taken as the source
 *   failing as a whole, as in metadata processing.
 */
class PreviewProcessor(
    private val catalog: CatalogDatabase,
    private val kept: KeptDatabase,
    private val files: PreviewFiles,
    private val codec: PreviewCodec,
    private val clock: Clock = Clock.systemUTC(),
    private val batchSize: Long = 50,
    private val maxConsecutiveFileFailures: Int = 5,
    private val thumbVersion: Long = Previews.THUMB_VERSION,
    private val masterVersion: Long = Previews.MASTER_VERSION,
) {
    private val fetchLock = Any()

    /** Derives every pending thumbnail of library folder [sourceId] from kept data. */
    fun deriveThumbnails(sourceId: Long, shouldContinue: () -> Boolean = { true }): ThumbnailReport {
        var report = ThumbnailReport()
        while (true) {
            val batch =
                catalog.previewQueries
                    .pendingThumbnails(sourceId, thumbVersion, batchSize)
                    .executeAsList()
            if (batch.isEmpty()) return report
            // Decode outside any transaction, then record the batch in one short one, so
            // status queries re-run once per batch and other writers never wait on a decode.
            val plans = mutableListOf<ThumbnailPlan>()
            for (item in batch) {
                if (!shouldContinue()) break
                plans += planThumbnail(item.content_key, item.orientation)
            }
            record(plans)
            plans.forEach { report = report.counting(it.from) }
            if (plans.size < batch.size) return report.copy(finished = false)
        }
    }

    /**
     * Fetches masters for library folder [sourceId], newest first, until done, out of
     * budget or time. [onProgress] receives the running totals after each item.
     */
    suspend fun fetchMasters(
        sourceId: Long,
        source: MediaSource,
        budget: DownloadBudget?,
        shouldContinue: () -> Boolean = { true },
        onProgress: (MasterReport) -> Unit = {},
    ): MasterReport =
        fetch({ source }, budget, shouldContinue, onProgress) { skipped ->
            catalog.previewQueries
                .pendingMasters(sourceId, batchSize + skipped.size, ::MasterItem)
                .executeAsList()
                .filterNot { it.assetId in skipped }
        }

    /** Fetches masters for the given assets only (those on screen), within [budget]. */
    suspend fun fetchMastersFor(
        assetIds: Collection<String>,
        sources: (sourceId: Long) -> MediaSource,
        budget: DownloadBudget?,
        shouldContinue: () -> Boolean = { true },
    ): MasterReport =
        // Every fetched item leaves preview_state.master set, so re-querying cannot loop.
        fetch(sources, budget, shouldContinue, onProgress = {}) { skipped ->
            catalog.previewQueries
                .pendingMastersAmong(assetIds, ::MasterItem)
                .executeAsList()
                .filterNot { it.assetId in skipped }
        }

    /**
     * The master for [assetId], fetching it from [sources] if it was never made. A user
     * read: no budget applies. A kept master is returned at once, without waiting for
     * a background fetch in progress.
     */
    fun openMaster(assetId: String, sources: (sourceId: Long) -> MediaSource): OpenedMaster {
        val content = catalog.previewQueries.contentOf(assetId).executeAsOneOrNull() ?: return OpenedMaster.Gone
        keptMaster(content.content_key)?.let { return it }
        val item =
            MasterItem(
                content.asset_id,
                content.kind,
                content.source_id,
                content.locator,
                content.content_key,
                content.orientation,
            )
        return when (val outcome = fetchOne(item, sources(item.sourceId), budget = null)) {
            is FetchOutcome.SourceFailed -> OpenedMaster.SourceFailed(outcome.error)
            else -> keptMaster(item.contentKey)!!
        }
    }

    /** The kept master's outcome; null when none is kept (or its file is gone). */
    private fun keptMaster(contentKey: String): OpenedMaster? {
        val row = kept.keptQueries.masterFor(contentKey).executeAsOneOrNull() ?: return null
        row.failure?.let { return OpenedMaster.Undecodable(it) }
        val file = files.master(contentKey)
        return if (file.isFile) OpenedMaster.Ready(file, row.width!!.toInt(), row.height!!.toInt()) else null
    }

    // Constructor matches the columns of the pending-master queries, so it is their mapper.
    private class MasterItem(
        val assetId: String,
        val kind: String,
        val sourceId: Long,
        val locator: String,
        val contentKey: String,
        val orientation: Long?,
    )

    private sealed interface FetchOutcome {
        class Kept(val bytesRead: Long) : FetchOutcome

        /** Kept before (a rebuilt catalog, or fetched meanwhile); only mirrored. */
        data object AlreadyKept : FetchOutcome

        data object Undecodable : FetchOutcome

        data object Deferred : FetchOutcome

        class SourceFailed(val error: SourceError) : FetchOutcome
    }

    private suspend fun fetch(
        sources: (sourceId: Long) -> MediaSource,
        budget: DownloadBudget?,
        shouldContinue: () -> Boolean,
        onProgress: (MasterReport) -> Unit,
        pending: (skipped: Set<String>) -> List<MasterItem>,
    ): MasterReport {
        var report = MasterReport()
        val skipped = mutableSetOf<String>()
        var failuresInARow = 0
        while (true) {
            val batch = pending(skipped)
            if (batch.isEmpty()) return report.copy(stop = StopReason.Done)
            for (item in batch) {
                currentCoroutineContext().ensureActive()
                if (!shouldContinue()) return report.copy(stop = StopReason.TimeUp)
                when (val outcome = fetchOne(item, sources(item.sourceId), budget)) {
                    is FetchOutcome.Kept -> {
                        failuresInARow = 0
                        report = report.copy(kept = report.kept + 1, bytesRead = report.bytesRead + outcome.bytesRead)
                    }

                    FetchOutcome.AlreadyKept -> {
                        report = report.copy(alreadyKept = report.alreadyKept + 1)
                    }

                    FetchOutcome.Undecodable -> {
                        failuresInARow = 0
                        report = report.copy(undecodable = report.undecodable + 1)
                    }

                    FetchOutcome.Deferred -> {
                        return report.copy(stop = StopReason.BudgetSpent)
                    }

                    is FetchOutcome.SourceFailed -> {
                        if (!outcome.error.perFile || ++failuresInARow >= maxConsecutiveFileFailures) {
                            return report.copy(stop = StopReason.SourceUnavailable(outcome.error))
                        }
                        skipped += item.assetId
                        report = report.copy(skipped = report.skipped + 1)
                    }
                }
                onProgress(report)
            }
        }
    }

    private fun fetchOne(item: MasterItem, source: MediaSource, budget: DownloadBudget?): FetchOutcome =
        synchronized(fetchLock) {
            val existing = kept.keptQueries.masterFor(item.contentKey).executeAsOneOrNull()
            // A kept row whose file is gone (app data partly cleared) is fetched again.
            if (existing != null && (existing.failure != null || files.master(item.contentKey).isFile)) {
                // Kept before the catalog knew (a rebuilt catalog): mirror it once.
                if (catalog.previewQueries
                        .stateOf(item.contentKey)
                        .executeAsOneOrNull()
                        ?.master == null
                ) {
                    deriveThumbnail(item.contentKey, item.orientation)
                }
                return FetchOutcome.AlreadyKept
            }
            if (budget != null && !budget.hasRoomForAnotherItem()) return FetchOutcome.Deferred

            val kind = MediaKind.fromDb(item.kind)
            var bytesRead = 0L
            val result =
                try {
                    source.open(item.locator).use { original ->
                        val counting =
                            object : SourceFile by original {
                                override fun read(position: Long, dst: ByteBuffer): Int =
                                    original.read(position, dst).also { if (it > 0) bytesRead += it }
                            }
                        codec.master(counting, kind)
                    }
                } catch (e: SourceException) {
                    MasterResult.SourceFailed(e.error)
                }
            when (result) {
                is MasterResult.SourceFailed -> {
                    FetchOutcome.SourceFailed(result.error)
                }

                is MasterResult.Undecodable -> {
                    keep(item.contentKey, image = null, bytesRead, failure = result.reason)
                    catalog.previewQueries.setMaster(item.contentKey, MASTER_UNDECODABLE)
                    FetchOutcome.Undecodable
                }

                is MasterResult.Encoded -> {
                    files.write(files.master(item.contentKey), result.image.bytes)
                    keep(item.contentKey, result.image, bytesRead, failure = null)
                    deriveThumbnail(item.contentKey, item.orientation, masterWebp = result.image.bytes)
                    FetchOutcome.Kept(bytesRead)
                }
            }
        }

    private fun keep(contentKey: String, image: EncodedImage?, bytesRead: Long, failure: String?) {
        kept.keptQueries.putMaster(
            Master(
                content_key = contentKey,
                master_version = masterVersion,
                width = image?.width?.toLong(),
                height = image?.height?.toLong(),
                bytes = image?.bytes?.size?.toLong(),
                source_bytes_read = bytesRead,
                created_at = clock.millis(),
                failure = failure,
            ),
        )
    }

    /**
     * Derives and records one thumbnail now (after a master was kept).
     * [masterWebp]: the master just written, so it is not read back from disk.
     */
    private fun deriveThumbnail(contentKey: String, orientation: Long?, masterWebp: ByteArray? = null) {
        record(listOf(planThumbnail(contentKey, orientation, masterWebp)))
    }

    /**
     * What deriving one thumbnail decided, with its new file already written; the
     * catalog changes are applied separately by [record].
     *
     * @property master the kept master's state to mirror into `preview_state.master`,
     *   when [mirrorMaster] (null there means "fetch again").
     * @property superseded the item's previous thumbnail file, deleted once recorded.
     */
    private class ThumbnailPlan(
        val contentKey: String,
        val from: ThumbnailFrom,
        val tier: String?,
        val rendered: ThumbnailResult.Encoded?,
        val mirrorMaster: Boolean,
        val master: String?,
        val superseded: File?,
    )

    /**
     * Renders the thumbnail for [contentKey] from the best kept input: its master, else
     * its embedded preview. Reads and decodes only; writes no catalog rows. Every plan
     * leaves the item not pending once recorded, so a pass cannot loop on it.
     */
    private fun planThumbnail(contentKey: String, orientation: Long?, masterWebp: ByteArray? = null): ThumbnailPlan {
        val master = kept.keptQueries.masterFor(contentKey).executeAsOneOrNull()
        var mirrorMaster = false
        var masterState: String? = null
        if (master != null && master.failure != null) {
            mirrorMaster = true
            masterState = MASTER_UNDECODABLE
        } else if (master != null) {
            val file = files.master(contentKey)
            val rendered =
                if (file.isFile) {
                    render(contentKey, TIER_MASTER, ThumbnailInput.Master(masterWebp ?: file.readBytes()))
                } else {
                    null
                }
            // Missing file: fetch again. Unrenderable master: never retried for this version.
            mirrorMaster = true
            masterState =
                when {
                    rendered != null -> MASTER_KEPT
                    file.isFile -> MASTER_UNDECODABLE
                    else -> null
                }
            if (rendered != null) {
                return plan(contentKey, ThumbnailFrom.Master, TIER_MASTER, rendered, mirrorMaster, masterState)
            }
        }
        val embedded = embeddedPreview(contentKey, orientation)?.let { render(contentKey, TIER_EMBEDDED, it) }
        if (embedded != null) {
            return plan(contentKey, ThumbnailFrom.Embedded, TIER_EMBEDDED, embedded, mirrorMaster, masterState)
        }
        return plan(contentKey, ThumbnailFrom.Nothing, null, null, mirrorMaster, masterState)
    }

    private fun plan(
        contentKey: String,
        from: ThumbnailFrom,
        tier: String?,
        rendered: ThumbnailResult.Encoded?,
        mirrorMaster: Boolean,
        master: String?,
    ): ThumbnailPlan {
        val previous = catalog.previewQueries.stateOf(contentKey).executeAsOneOrNull()
        val oldTier = previous?.thumb_tier
        val oldVersion = previous?.thumb_version
        val old = if (oldTier != null && oldVersion != null) files.thumbnail(contentKey, oldTier, oldVersion) else null
        val new = tier?.let { files.thumbnail(contentKey, it, thumbVersion) }
        return ThumbnailPlan(contentKey, from, tier, rendered, mirrorMaster, master, old.takeIf { it != new })
    }

    /** Records [plans] in one transaction, then deletes the thumbnail files they superseded. */
    private fun record(plans: List<ThumbnailPlan>) {
        if (plans.isEmpty()) return
        catalog.transaction {
            for (plan in plans) {
                if (plan.mirrorMaster) catalog.previewQueries.setMaster(plan.contentKey, plan.master)
                val rendered = plan.rendered
                catalog.previewQueries.setThumbnail(
                    plan.contentKey,
                    thumbVersion,
                    plan.tier,
                    rendered?.image?.width?.toLong(),
                    rendered?.image?.height?.toLong(),
                    rendered?.thumbHash,
                )
            }
        }
        plans.forEach { it.superseded?.delete() }
    }

    /** Writes the thumbnail file; null when [input] cannot be decoded. */
    private fun render(contentKey: String, tier: String, input: ThumbnailInput): ThumbnailResult.Encoded? =
        when (val result = codec.thumbnail(input)) {
            is ThumbnailResult.Undecodable -> {
                null
            }

            is ThumbnailResult.Encoded -> {
                result.also {
                    files.write(files.thumbnail(contentKey, tier, thumbVersion), it.image.bytes)
                }
            }
        }

    /** The embedded preview's bytes, from kept header blocks only; null when there are none. */
    private fun embeddedPreview(contentKey: String, orientation: Long?): ThumbnailInput.Embedded? {
        val dump = kept.keptQueries.dumpFor(contentKey).executeAsOneOrNull() ?: return null
        val preview = EmbeddedPreview.locate(RawTags.decode(dump.tags)) ?: return null
        val first = preview.offset / CRYPT_BLOCK_SIZE
        val last = (preview.offset + preview.length - 1) / CRYPT_BLOCK_SIZE
        val blocks = kept.keptQueries.blocksBetween(contentKey, first, last).executeAsList()
        // Dumps from extractor 2 predate keeping these bytes; the item waits for re-extraction.
        if (blocks.size.toLong() != last - first + 1) return null
        val bytes = ByteArray(preview.length)
        var written = 0
        for (block in blocks) {
            val blockStart = block.block_index * CRYPT_BLOCK_SIZE
            val from = maxOf(preview.offset - blockStart, 0).toInt()
            val n = minOf(block.data_.size - from, preview.length - written)
            if (n <= 0) return null
            System.arraycopy(block.data_, from, bytes, written, n)
            written += n
        }
        return if (written == preview.length) ThumbnailInput.Embedded(preview, bytes, orientation?.toInt()) else null
    }

    private enum class ThumbnailFrom { Master, Embedded, Nothing }

    private fun ThumbnailReport.counting(from: ThumbnailFrom) =
        when (from) {
            ThumbnailFrom.Master -> copy(fromMasters = fromMasters + 1)
            ThumbnailFrom.Embedded -> copy(fromEmbedded = fromEmbedded + 1)
            ThumbnailFrom.Nothing -> copy(waitingForMaster = waitingForMaster + 1)
        }

    private companion object {
        const val MASTER_KEPT = "kept"
        const val MASTER_UNDECODABLE = "undecodable"
        const val TIER_MASTER = "master"
        const val TIER_EMBEDDED = "embedded"
    }
}

/** Outcome of [PreviewProcessor.deriveThumbnails]. */
data class ThumbnailReport(
    val fromMasters: Int = 0,
    val fromEmbedded: Int = 0,
    val waitingForMaster: Int = 0,
    /** False when stopped by `shouldContinue` with thumbnails still pending. */
    val finished: Boolean = true,
)

/** Outcome of [PreviewProcessor.fetchMasters] and [PreviewProcessor.fetchMastersFor]. */
data class MasterReport(
    val kept: Int = 0,
    /** Masters found already kept, e.g. after a catalog rebuild; no download. */
    val alreadyKept: Int = 0,
    val bytesRead: Long = 0,
    val undecodable: Int = 0,
    val skipped: Int = 0,
    val stop: StopReason = StopReason.Done,
)

/** Outcome of [PreviewProcessor.openMaster]. */
sealed interface OpenedMaster {
    data class Ready(val file: File, val width: Int, val height: Int) : OpenedMaster

    data class Undecodable(val reason: String) : OpenedMaster

    data class SourceFailed(val error: SourceError) : OpenedMaster

    /** The asset no longer exists or its file is missing. */
    data object Gone : OpenedMaster
}
