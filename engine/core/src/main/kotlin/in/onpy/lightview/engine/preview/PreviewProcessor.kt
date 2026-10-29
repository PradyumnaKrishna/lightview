// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.preview

import `in`.onpy.lightview.engine.budget.DownloadBudget
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.io.CRYPT_BLOCK_SIZE
import `in`.onpy.lightview.engine.io.counting
import `in`.onpy.lightview.engine.io.readUpTo
import `in`.onpy.lightview.engine.kept.KeptBlocksFile
import `in`.onpy.lightview.engine.kept.db.KeptDatabase
import `in`.onpy.lightview.engine.kept.db.Master
import `in`.onpy.lightview.engine.metadata.RawTags
import `in`.onpy.lightview.engine.metadata.StopReason
import `in`.onpy.lightview.engine.source.MediaKind
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.SourceFile
import `in`.onpy.lightview.engine.source.check
import `in`.onpy.lightview.engine.work.Activity
import `in`.onpy.lightview.engine.work.WorkAttempts
import `in`.onpy.lightview.engine.work.WorkTargets
import `in`.onpy.lightview.engine.work.nameOf
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.time.Clock
import java.util.TreeMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import kotlin.coroutines.cancellation.CancellationException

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
 * One instance per engine: each original is claimed while it is fetched, so the
 * worker, on-screen requests and the viewer never download the same one twice at
 * once; the viewer waits for a fetch of its item already under way.
 *
 * @param activity reports each download, with its bytes as they arrive, for the
 *   app's Activity page.
 * @param attempts counts each background download before it starts, as in metadata
 *   processing: a file that keeps failing, or kills the process while it decodes,
 *   waits out a growing backoff and is finally set aside. User reads ignore it.
 * @param parallelFetches originals one pass downloads at once. Photos up to
 *   [maxPrefetchBytes] are read whole into memory side by side, and only their decode,
 *   which needs the most memory, waits for the codec (Android's decodes one at a
 *   time). Videos stream through the codec: their frame needs only part of the file.
 * @param readDispatcher where downloads run; they block on the network.
 */
class PreviewProcessor(
    private val catalog: CatalogDatabase,
    private val kept: KeptDatabase,
    private val files: PreviewFiles,
    private val codec: PreviewCodec,
    private val clock: Clock = Clock.systemUTC(),
    private val attempts: WorkAttempts = WorkAttempts(catalog, clock),
    private val activity: Activity = Activity(clock),
    private val batchSize: Long = 50,
    private val thumbVersion: Long = Previews.THUMB_VERSION,
    private val masterVersion: Long = Previews.MASTER_VERSION,
    private val parallelFetches: Int = 3,
    private val maxPrefetchBytes: Int = 16 shl 20,
    private val readDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    /** Content keys being fetched now; each latch opens once its fetch is recorded or abandoned. */
    private val inProgress = ConcurrentHashMap<String, CountDownLatch>()

    /** Derives every pending thumbnail of library folder [sourceId] from kept data. */
    fun deriveThumbnails(sourceId: Long, shouldContinue: () -> Boolean = { true }): ThumbnailReport {
        WorkTargets.thumbnails(catalog, thumbVersion)
        var report = ThumbnailReport()
        while (true) {
            val batch =
                catalog.previewQueries
                    .pendingThumbnails(sourceId, batchSize)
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
     *
     * @param since only items captured from then (wall clock read as UTC, as
     *   `local_date_time`): the user's preview scope.
     */
    suspend fun fetchMasters(
        sourceId: Long,
        source: MediaSource,
        budget: DownloadBudget?,
        since: Long = Long.MIN_VALUE,
        shouldContinue: suspend () -> Boolean = { true },
        onProgress: (MasterReport) -> Unit = {},
    ): MasterReport =
        fetch({ source }, budget, shouldContinue, onProgress) { skipped ->
            catalog.previewQueries
                .pendingMasters(sourceId, since, clock.millis(), batchSize + skipped.size, ::MasterItem)
                .executeAsList()
                .filterNot { it.assetId in skipped }
        }

    /** Fetches masters for the given assets only (those on screen) captured from [since], within [budget]. */
    suspend fun fetchMastersFor(
        assetIds: Collection<String>,
        sources: (sourceId: Long) -> MediaSource,
        budget: DownloadBudget?,
        since: Long = Long.MIN_VALUE,
        shouldContinue: suspend () -> Boolean = { true },
    ): MasterReport =
        // Every fetched item leaves preview_state.master set, so re-querying cannot loop.
        fetch(sources, budget, shouldContinue, onProgress = {}) { skipped ->
            catalog.previewQueries
                .pendingMastersAmong(assetIds, since, clock.millis(), ::MasterItem)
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
        return when (val outcome = fetchNow(item, sources(item.sourceId))) {
            is FetchOutcome.SourceFailed -> OpenedMaster.SourceFailed(outcome.error)
            else -> keptMaster(item.contentKey)!!
        }
    }

    /** Fetches [item] on this thread for the viewer, or waits for a fetch of it already under way. */
    private fun fetchNow(item: MasterItem, source: MediaSource): FetchOutcome {
        while (true) {
            val claim = claim(item.contentKey)
            if (claim == null) {
                inProgress[item.contentKey]?.await()
                // That fetch failed when nothing is kept: try it here.
                if (keptMaster(item.contentKey) != null) return FetchOutcome.AlreadyKept
                continue
            }
            try {
                return when (val step = prepare(item, budget = null)) {
                    is Step.Done -> {
                        step.outcome
                    }

                    is Step.Download -> {
                        val work = activity.start(Activity.Stage.Opening, item.assetId, nameOf(item.locator))
                        finish(item, download(step, source, work)).also { it.finishing(work) }
                    }
                }
            } finally {
                release(item.contentKey, claim)
            }
        }
    }

    /** Claims [contentKey] for one fetch; null when another fetch holds it. */
    private fun claim(contentKey: String): CountDownLatch? {
        val latch = CountDownLatch(1)
        return if (inProgress.putIfAbsent(contentKey, latch) == null) latch else null
    }

    private fun release(contentKey: String, claim: CountDownLatch) {
        inProgress.remove(contentKey, claim)
        claim.countDown()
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

        class SourceFailed(val error: SourceError, val detail: String?) : FetchOutcome
    }

    /** Decided before any download, or a download to make; see [prepare]. */
    private sealed interface Step {
        class Done(val outcome: FetchOutcome) : Step

        class Download(val item: MasterItem, val kind: MediaKind, val keptBlocks: TreeMap<Long, ByteArray>) : Step
    }

    /** A finished download, not yet recorded. [bytesRead] counts bytes read from the source only. */
    private class Downloaded(val result: MasterResult, val bytesRead: Long)

    /** An item downloading on [readDispatcher], holding its [claim]. */
    private class InFlight(
        val item: MasterItem,
        val claim: CountDownLatch,
        val work: Activity.Work,
        val download: Deferred<Downloaded>,
    )

    /**
     * Downloads up to [parallelFetches] originals at once; claims, budget checks and
     * recording stay on the caller's coroutine, in the items' order. An item another
     * fetch holds is left for that fetch to record.
     */
    private suspend fun fetch(
        sources: (sourceId: Long) -> MediaSource,
        budget: DownloadBudget?,
        shouldContinue: suspend () -> Boolean,
        onProgress: (MasterReport) -> Unit,
        pending: (skipped: Set<String>) -> List<MasterItem>,
    ): MasterReport {
        var report = MasterReport()
        // Items another fetch holds (the viewer, on-screen requests); failed items are
        // deferred by their attempt instead.
        val skipped = mutableSetOf<String>()
        var stop: StopReason? = null

        suspend fun account(item: MasterItem, outcome: FetchOutcome) {
            when (outcome) {
                is FetchOutcome.Kept -> {
                    report = report.copy(kept = report.kept + 1, bytesRead = report.bytesRead + outcome.bytesRead)
                }

                FetchOutcome.AlreadyKept -> {
                    report = report.copy(alreadyKept = report.alreadyKept + 1)
                }

                FetchOutcome.Undecodable -> {
                    report = report.copy(undecodable = report.undecodable + 1)
                }

                FetchOutcome.Deferred -> {
                    stop = stop ?: StopReason.BudgetSpent
                }

                is FetchOutcome.SourceFailed -> {
                    val sourceDown = if (stop == null) blame(item, outcome, sources(item.sourceId)) else outcome.error
                    if (sourceDown != null) {
                        attempts.refund(WorkAttempts.Stage.Master, item.contentKey)
                        stop = stop ?: StopReason.SourceUnavailable(sourceDown)
                        return
                    }
                    report = report.copy(skipped = report.skipped + 1)
                }
            }
            onProgress(report)
        }

        while (true) {
            val batch = pending(skipped)
            if (batch.isEmpty()) return report.copy(stop = StopReason.Done)
            coroutineScope {
                val inFlight = ArrayDeque<InFlight>()

                suspend fun settleOldest() {
                    val oldest = inFlight.first()
                    val outcome =
                        try {
                            finish(oldest.item, oldest.download.await())
                        } finally {
                            release(oldest.item.contentKey, oldest.claim)
                        }
                    inFlight.removeFirst()
                    outcome.finishing(oldest.work)
                    account(oldest.item, outcome)
                }

                try {
                    for (item in batch) {
                        currentCoroutineContext().ensureActive()
                        if (!shouldContinue()) {
                            stop = StopReason.TimeUp
                            break
                        }
                        if (inFlight.size >= parallelFetches) settleOldest()
                        if (stop != null) break
                        val claim = claim(item.contentKey)
                        if (claim == null) {
                            skipped += item.assetId
                            continue
                        }
                        when (val step = prepare(item, budget)) {
                            is Step.Done -> {
                                release(item.contentKey, claim)
                                account(item, step.outcome)
                                if (stop != null) break
                            }

                            is Step.Download -> {
                                val source = sources(item.sourceId)
                                attempts.begin(WorkAttempts.Stage.Master, item.contentKey, item.assetId)
                                val work = activity.start(Activity.Stage.Preview, item.assetId, nameOf(item.locator))
                                inFlight +=
                                    InFlight(item, claim, work, async(readDispatcher) { download(step, source, work) })
                            }
                        }
                    }
                    while (inFlight.isNotEmpty()) settleOldest()
                } catch (e: CancellationException) {
                    // Stopped part-way: the downloads in flight say nothing about their files.
                    // Any other exception is a crash, and stays counted against the file.
                    inFlight.forEach {
                        attempts.refund(WorkAttempts.Stage.Master, it.item.contentKey)
                        it.work.finish(Activity.Outcome.Stopped)
                    }
                    throw e
                } finally {
                    // The viewer must not wait on claims nobody will release.
                    inFlight.forEach { release(it.item.contentKey, it.claim) }
                }
            }
            stop?.let { return report.copy(stop = it) }
        }
    }

    /**
     * Decides whether a source failure is [item]'s own: a per-file error while the
     * source still answers [MediaSource.check] is recorded against the file, which then
     * waits out its backoff. Returns the source's error when the source is at fault.
     */
    private suspend fun blame(item: MasterItem, failure: FetchOutcome.SourceFailed, source: MediaSource): SourceError? {
        if (!failure.error.perFile) return failure.error
        withContext(readDispatcher) { source.check() }?.let { return it }
        attempts.fail(WorkAttempts.Stage.Master, item.contentKey, failure.error, failure.detail)
        return null
    }

    /** Ends [work] with this outcome. */
    private fun FetchOutcome.finishing(work: Activity.Work) =
        when (this) {
            is FetchOutcome.SourceFailed -> work.finish(Activity.Outcome.Failed, detail ?: error.name)
            FetchOutcome.Undecodable -> work.finish(Activity.Outcome.Failed, "This phone can't decode it")
            else -> work.finish(Activity.Outcome.Done)
        }

    /** Decides whether [item] needs a download; mirrors a master kept before the catalog knew. */
    private fun prepare(item: MasterItem, budget: DownloadBudget?): Step {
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
            return Step.Done(FetchOutcome.AlreadyKept)
        }
        if (budget != null && !budget.hasRoomForAnotherItem()) return Step.Done(FetchOutcome.Deferred)
        // Header blocks metadata processing kept are not downloaded again; for a video
        // they often hold the index its frame is found through.
        val keptBlocks =
            kept.keptQueries
                .blocksFor(item.contentKey)
                .executeAsList()
                .associateTo(TreeMap()) { it.block_index to it.data_ }
        return Step.Download(item, MediaKind.fromDb(item.kind), keptBlocks)
    }

    /** Reads the original and makes its master; touches no database, so downloads can run side by side. */
    private fun download(step: Step.Download, source: MediaSource, work: Activity.Work): Downloaded {
        val result =
            try {
                source.open(step.item.locator).use { original ->
                    work.mark("open")
                    val file = KeptBlocksFile(step.keptBlocks, original.counting(work::read))
                    // A photo is read whole; a video only as far as its frame needs.
                    if (step.kind == MediaKind.Image) work.expect(file.size - step.keptBlocks.values.sumOf { it.size })
                    if (step.kind == MediaKind.Image && file.size <= maxPrefetchBytes) {
                        val whole = file.readWhole()
                        work.mark("downloaded")
                        codec.master(InMemoryFile(whole), step.kind)
                    } else {
                        codec.master(file, step.kind)
                    }
                }
            } catch (e: SourceException) {
                MasterResult.SourceFailed(e.error, e.message)
            }
        work.mark("decoded")
        return Downloaded(result, work.bytesRead)
    }

    /** Keeps and records a download's master; on the caller's coroutine. */
    private fun finish(item: MasterItem, downloaded: Downloaded): FetchOutcome =
        when (val result = downloaded.result) {
            is MasterResult.SourceFailed -> {
                FetchOutcome.SourceFailed(result.error, result.detail)
            }

            is MasterResult.Undecodable -> {
                attempts.finish(WorkAttempts.Stage.Master, item.contentKey)
                keep(item.contentKey, image = null, downloaded.bytesRead, failure = result.reason)
                catalog.previewQueries.setMaster(item.contentKey, MASTER_UNDECODABLE)
                FetchOutcome.Undecodable
            }

            is MasterResult.Encoded -> {
                files.write(files.master(item.contentKey), result.image.bytes)
                keep(item.contentKey, result.image, downloaded.bytesRead, failure = null)
                attempts.finish(WorkAttempts.Stage.Master, item.contentKey)
                deriveThumbnail(item.contentKey, item.orientation, masterWebp = result.image.bytes)
                FetchOutcome.Kept(downloaded.bytesRead)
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

/**
 * The whole file, read before decoding.
 *
 * @throws SourceException with [SourceError.Changed] when it ends before its listed size.
 */
private fun SourceFile.readWhole(): ByteArray {
    val bytes = readUpTo(0, size.toInt())
    if (bytes.size.toLong() != size) throw SourceException(SourceError.Changed, "Original shorter than its listed size")
    return bytes
}

/** An original already read into memory. */
private class InMemoryFile(private val bytes: ByteArray) : SourceFile {
    override val size: Long get() = bytes.size.toLong()

    override fun read(position: Long, dst: ByteBuffer): Int {
        if (position >= size) return -1
        val n = minOf(dst.remaining(), bytes.size - position.toInt())
        dst.put(bytes, position.toInt(), n)
        return n
    }

    override fun close() = Unit
}
