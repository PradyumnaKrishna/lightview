// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.preview

import `in`.onpy.lightview.engine.budget.DownloadBudget
import `in`.onpy.lightview.engine.budget.Reservation
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.io.CRYPT_BLOCK_SIZE
import `in`.onpy.lightview.engine.io.LocalStorage
import `in`.onpy.lightview.engine.io.StallWatch
import `in`.onpy.lightview.engine.io.StorageFull
import `in`.onpy.lightview.engine.io.counting
import `in`.onpy.lightview.engine.io.readBlock
import `in`.onpy.lightview.engine.io.readUpTo
import `in`.onpy.lightview.engine.io.writing
import `in`.onpy.lightview.engine.kept.KeptBlocksFile
import `in`.onpy.lightview.engine.kept.db.KeptDatabase
import `in`.onpy.lightview.engine.kept.db.Master
import `in`.onpy.lightview.engine.metadata.RawTags
import `in`.onpy.lightview.engine.metadata.StopReason
import `in`.onpy.lightview.engine.source.MediaKind
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.ReadPattern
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
import java.time.Duration
import java.util.TreeMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import kotlin.coroutines.cancellation.CancellationException

/**
 * Masters are kept (file, then `kept.db` row) before the catalog records them, so a crash in
 * between costs no download: the next pass only mirrors the kept master.
 *
 * - [deriveThumbnails] is local: from a kept master, else from the embedded preview in
 *   kept header blocks. It has no source, so it cannot download.
 * - [fetchMasters] and [fetchMastersFor] read originals within the daily budget: each
 *   download first reserves its bytes (a photo's whole file, a video's capped range;
 *   see [DownloadBudget]), and one that does not fit waits for tomorrow.
 * - [openMaster] is a user read: counted by the caller's metered source, never blocked.
 *
 * Masters are kept (file, then `kept.db` row) before the catalog's `preview_state`
 * records them, so a crash in between costs no download: the next pass finds the kept
 * master and only mirrors it. A source failure records nothing for its item.
 *
 * Background work pauses while local storage is below its floor, or when a write
 * finds it full ([LocalStorage]): the pass stops with [StopReason.LocalResource] and
 * refunds the attempts in progress, so no item is charged for it.
 *
 * One instance per engine: each original is claimed while it is fetched, so the
 * worker, on-screen requests and the viewer never download the same one twice at
 * once; the viewer waits for a fetch of its item already under way.
 *
 * A photo with a full-size embedded preview ([LargePreview]: most RAW files, camera
 * JPEGs with an MPF preview) has its master made from that preview, reading only its
 * byte range. Either way the master is kept, so a rebuild never downloads it again.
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
 * @param prefetchMemoryBytes the most whole photos held in memory at once, across
 *   every fetch this processor runs (background passes and the photos on screen
 *   alike); a download waits for room rather than running the app out of memory.
 * @param readDispatcher where downloads run; they block on the network.
 * @param stallLimit how long one read of an original may wait for data before the
 *   download is ended and counted against its file ([StallWatch]). The viewer's own
 *   downloads, and the viewer waiting on a background one, are bounded by it too.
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
    private val decoderVersion: Long = Previews.DECODER_VERSION,
    private val parallelFetches: Int = 3,
    private val maxPrefetchBytes: Int = 16 shl 20,
    prefetchMemoryBytes: Int = 48 shl 20,
    private val readDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val storage: LocalStorage = LocalStorage.Unchecked,
    private val stallLimit: Duration = Duration.ofSeconds(60),
) {
    /** Room for whole photos in memory, in KiB; see `prefetchMemoryBytes`. */
    private val prefetchMemory =
        Semaphore(prefetchMemoryBytes shr 10).also {
            require(maxPrefetchBytes <= prefetchMemoryBytes) { "A photo read whole must fit in the prefetch memory" }
        }

    /** Content keys being fetched now; each latch opens once its fetch is recorded or abandoned. */
    private val inProgress = ConcurrentHashMap<String, CountDownLatch>()

    /**
     * Derives every pending thumbnail of library folder [sourceId] from kept data; stops
     * early, with [ThumbnailReport.storageFull], while local storage is low.
     */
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
            try {
                for (item in batch) {
                    if (!shouldContinue()) break
                    storage.check()?.let { return report.copy(finished = false, storageFull = it) }
                    plans += planThumbnail(item.content_key, item.orientation)
                }
                record(plans)
            } catch (e: Exception) {
                return report.copy(finished = false, storageFull = LocalStorage.fullIn(e) ?: throw e)
            }
            plans.forEach { report = report.counting(it.from) }
            if (plans.size < batch.size) return report.copy(finished = false)
        }
    }

    /**
     * Makes the masters of [contentKeys] due again, forgetting that they could not be
     * made: the user's retry of items no preview could be made for. Their originals
     * are downloaded again by the next fetch, within its budget.
     */
    fun retryMasters(contentKeys: Collection<String>) {
        if (contentKeys.isEmpty()) return
        for (chunk in contentKeys.chunked(CHUNK)) {
            // The catalog first: interrupted between the two, the item is as it was, since
            // prepare mirrors a kept row back to the catalog.
            catalog.previewQueries.forgetMasters(chunk)
            kept.keptQueries.forgetMasters(chunk)
            chunk.forEach { files.master(it).delete() }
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
        onProgress: (MasterReport) -> Unit = {},
    ): MasterReport =
        // Every fetched item leaves preview_state.master set, so re-querying cannot loop.
        fetch(sources, budget, shouldContinue, onProgress) { skipped ->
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
                content.size,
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
        val size: Long,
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

        /** A download to make, within [reservation] (null for the user's reads, and without a budget). */
        class Download(
            val item: MasterItem,
            val kind: MediaKind,
            val keptBlocks: TreeMap<Long, ByteArray>,
            val reservation: Reservation?,
        ) : Step
    }

    /** A finished download, not yet recorded. [bytesRead] counts bytes read from the source only. */
    private class Downloaded(val result: MasterResult, val bytesRead: Long)

    /** An item downloading on [readDispatcher], holding its [claim] and its [reservation]. */
    private class InFlight(
        val item: MasterItem,
        val claim: CountDownLatch,
        val work: Activity.Work,
        val reservation: Reservation?,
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
        // Failures an older decoder recorded get one more try with this one, unless the
        // user ignores them.
        val outdated = kept.keptQueries.outdatedFailures(decoderVersion).executeAsList()
        val ignored = outdated.chunked(CHUNK).flatMap { catalog.workQueries.ignoredMasters(it).executeAsList() }.toSet()
        retryMasters(outdated - ignored)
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
                            val downloaded = oldest.download.await()
                            oldest.reservation?.settle()
                            if (oldest.reservation?.refused == true) {
                                attempts.refund(WorkAttempts.Stage.Master, oldest.item.contentKey)
                                FetchOutcome.Deferred
                            } else {
                                finish(oldest.item, downloaded)
                            }
                        } finally {
                            release(oldest.item.contentKey, oldest.claim)
                        }
                    inFlight.removeFirst()
                    outcome.finishing(oldest.work)
                    account(oldest.item, outcome)
                }

                // The downloads in flight say nothing about their files.
                fun refundInFlight() =
                    inFlight.forEach {
                        attempts.refund(WorkAttempts.Stage.Master, it.item.contentKey)
                        it.work.finish(Activity.Outcome.Stopped)
                    }

                try {
                    for (item in batch) {
                        currentCoroutineContext().ensureActive()
                        if (!shouldContinue()) {
                            stop = StopReason.TimeUp
                            break
                        }
                        storage.check()?.let { stop = StopReason.LocalResource(it) }
                        if (inFlight.size >= parallelFetches) settleOldest()
                        if (stop != null) break
                        val claim = claim(item.contentKey)
                        if (claim == null) {
                            skipped += item.assetId
                            continue
                        }
                        var step = prepare(item, budget)
                        // Out of budget beside the downloads in flight: they may settle below their reservations.
                        while (step.isDeferred && inFlight.isNotEmpty()) {
                            settleOldest()
                            step = prepare(item, budget)
                        }
                        when (step) {
                            is Step.Done -> {
                                release(item.contentKey, claim)
                                account(item, step.outcome)
                                if (stop != null) break
                            }

                            is Step.Download -> {
                                val source = sources(item.sourceId)
                                try {
                                    attempts.begin(WorkAttempts.Stage.Master, item.contentKey, item.assetId)
                                } catch (e: Exception) {
                                    // A full catalog, say: nothing was read, so nothing is counted.
                                    step.reservation?.settle()
                                    release(item.contentKey, claim)
                                    throw e
                                }
                                val work = activity.start(Activity.Stage.Preview, item.assetId, nameOf(item.locator))
                                inFlight +=
                                    InFlight(
                                        item,
                                        claim,
                                        work,
                                        step.reservation,
                                        async(readDispatcher) { download(step, source, work) },
                                    )
                            }
                        }
                    }
                    while (inFlight.isNotEmpty()) settleOldest()
                } catch (e: CancellationException) {
                    // Stopped part-way. Any other exception is a crash, and stays counted
                    // against the file.
                    refundInFlight()
                    throw e
                } catch (e: Exception) {
                    val full = LocalStorage.fullIn(e) ?: throw e
                    // The item being recorded is still in flight, so it is refunded too.
                    refundInFlight()
                    stop = StopReason.LocalResource(full)
                } finally {
                    // The viewer must not wait on claims nobody will release; a settled
                    // reservation also stops a download still reading at its next read.
                    inFlight.forEach {
                        it.reservation?.settle()
                        release(it.item.contentKey, it.claim)
                    }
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
            FetchOutcome.Deferred -> work.finish(Activity.Outcome.Stopped, "Today's download limit is reached")
            else -> work.finish(Activity.Outcome.Done)
        }

    private val Step.isDeferred get() = this is Step.Done && outcome == FetchOutcome.Deferred

    /**
     * Decides whether [item] needs a download, and reserves its bytes in [budget];
     * [FetchOutcome.Deferred] when they do not fit. Mirrors a master kept before the
     * catalog knew.
     */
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
        // Header blocks metadata processing kept are not downloaded again; for a video
        // they often hold the index its frame is found through.
        val keptBlocks =
            kept.keptQueries
                .blocksFor(item.contentKey)
                .executeAsList()
                .associateTo(TreeMap()) { it.block_index to it.data_ }
        val kind = MediaKind.fromDb(item.kind)
        // A photo is read whole; a video as far as its frame needs, usually within the cap,
        // and a read past it grows the reservation while today has room.
        val unkept = (item.size - keptBlocks.values.sumOf { it.size.toLong() }).coerceAtLeast(0)
        val expected = if (kind == MediaKind.Video) minOf(unkept, VIDEO_RESERVATION_BYTES) else unkept
        val reservation =
            if (budget == null) null else budget.reserve(expected) ?: return Step.Done(FetchOutcome.Deferred)
        return Step.Download(item, kind, keptBlocks, reservation)
    }

    /** Reads the original and makes its master; touches no database, so downloads can run side by side. */
    private fun download(step: Step.Download, source: MediaSource, work: Activity.Work): Downloaded {
        val watch = StallWatch(stallLimit)
        val watched =
            object : MediaSource by source {
                override fun open(locator: String, pattern: ReadPattern) = watch.watch(source.open(locator, pattern))
            }
        val stall =
            MasterResult.SourceFailed(
                SourceError.ReadFailed,
                "Received nothing for ${stallLimit.toSeconds()} s",
            )
        val result =
            try {
                when (step.kind) {
                    MediaKind.Image -> photoMaster(step, watched, work)
                    MediaKind.Video -> streamedMaster(step, watched, work)
                }
            } catch (e: SourceException) {
                MasterResult.SourceFailed(e.error, e.message)
            } catch (e: Exception) {
                if (!watch.stalled) throw e
                stall
            }
        // A decoder may report a read that ended as undecodable. A stall is the file's
        // read failure, retried after its backoff, never a final verdict on the file.
        if (watch.stalled) return Downloaded(stall, work.bytesRead).also { work.mark("stalled") }
        work.mark("decoded")
        return Downloaded(result, work.bytesRead)
    }

    /**
     * A photo's master: from its embedded full-size preview when it has one, reading
     * only that range; otherwise from the whole photo, read into memory in one range per
     * gap between kept blocks, or streamed when larger than [maxPrefetchBytes]. Reads
     * go through the step's reservation, which settles to what was read.
     */
    private fun photoMaster(step: Step.Download, source: MediaSource, work: Activity.Work): MasterResult {
        source.open(step.item.locator, ReadPattern.Ranges).use { opened ->
            work.mark("open")
            val original = step.reservation?.meter(opened) ?: opened
            val file = KeptBlocksFile(step.keptBlocks, original.counting(work::read))
            LargePreview.read(SmallReadsInBlocks(file, step.keptBlocks))?.let { jpeg ->
                work.mark("downloaded")
                val master = codec.master(MasterInput.Preview(jpeg, step.item.orientation?.toInt()))
                // A preview this device cannot decode still leaves the photo itself to try.
                if (master !is MasterResult.Undecodable) return master
            }
            if (file.size <= maxPrefetchBytes) {
                work.expect(work.bytesRead + file.size - step.keptBlocks.values.sumOf { it.size })
                // Held from reading the photo until its decode is done, while it is in memory.
                val kib = ((file.size + 1023) shr 10).toInt()
                prefetchMemory.acquire(kib)
                try {
                    val whole = file.readWhole()
                    work.mark("downloaded")
                    return codec.master(MasterInput.Original(InMemoryFile(whole), MediaKind.Image))
                } finally {
                    prefetchMemory.release(kib)
                }
            }
        }
        return streamedMaster(step, source, work)
    }

    /** A master decoded while streaming the original: a video's frame, or a photo too large to hold. */
    private fun streamedMaster(step: Step.Download, source: MediaSource, work: Activity.Work): MasterResult =
        source.open(step.item.locator, ReadPattern.Sequential).use { opened ->
            work.mark("open")
            val original = step.reservation?.meter(opened) ?: opened
            val file = KeptBlocksFile(step.keptBlocks, original.counting(work::read))
            // A photo is read whole; a video only as far as its frame needs.
            if (step.kind == MediaKind.Image) {
                work.expect(work.bytesRead + file.size - step.keptBlocks.values.sumOf { it.size })
            }
            codec.master(MasterInput.Original(file, step.kind))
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
                decoder_version = decoderVersion,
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
        catalog.writing {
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
        /**
         * What a video's poster frame is expected to read: the 543 MB fixture video's
         * frame took under 1 MB, and a few times that covers an index at the far end.
         */
        const val VIDEO_RESERVATION_BYTES = 8L shl 20

        /** Keys per `IN` list, well under SQLite's variable limit. */
        const val CHUNK = 500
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
    /** False when stopped by `shouldContinue` or [storageFull] with thumbnails still pending. */
    val finished: Boolean = true,
    /** Set when local storage was low or full; see [LocalStorage]. */
    val storageFull: StorageFull? = null,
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

/**
 * [file] with every read smaller than a block served from whole blocks, fetched once
 * into [blocks] when missing. Locating a preview reads the file's structure in small
 * pieces; this fetches each block once, in one request, and a [KeptBlocksFile] over the
 * same [blocks] then serves them locally to the reads that follow. Larger reads (the
 * preview itself) pass straight through, so the blocks held stay few.
 */
private class SmallReadsInBlocks(private val file: SourceFile, private val blocks: MutableMap<Long, ByteArray>) :
    SourceFile by file {
    override fun read(position: Long, dst: ByteBuffer): Int {
        if (dst.remaining() >= CRYPT_BLOCK_SIZE) return file.read(position, dst)
        if (position >= size) return -1
        val index = position / CRYPT_BLOCK_SIZE
        val block = blocks.getOrPut(index) { file.readBlock(index) }
        val offset = (position - index * CRYPT_BLOCK_SIZE).toInt()
        val n = minOf(dst.remaining(), block.size - offset)
        dst.put(block, offset, n)
        return n
    }
}

/** An original already read into memory. */
internal class InMemoryFile(private val bytes: ByteArray) : SourceFile {
    override val size: Long get() = bytes.size.toLong()

    override fun read(position: Long, dst: ByteBuffer): Int {
        if (position >= size) return -1
        val n = minOf(dst.remaining(), bytes.size - position.toInt())
        dst.put(bytes, position.toInt(), n)
        return n
    }

    override fun close() = Unit
}
