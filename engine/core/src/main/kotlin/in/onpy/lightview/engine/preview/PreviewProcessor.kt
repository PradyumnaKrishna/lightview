// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.preview

import `in`.onpy.lightview.engine.budget.DownloadBudget
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.io.BlockFile
import `in`.onpy.lightview.engine.io.CRYPT_BLOCK_SIZE
import `in`.onpy.lightview.engine.io.LocalStorage
import `in`.onpy.lightview.engine.io.StorageFull
import `in`.onpy.lightview.engine.io.counting
import `in`.onpy.lightview.engine.io.readBlock
import `in`.onpy.lightview.engine.io.readUpTo
import `in`.onpy.lightview.engine.io.writing
import `in`.onpy.lightview.engine.kept.db.Master
import `in`.onpy.lightview.engine.metadata.RawTags
import `in`.onpy.lightview.engine.metadata.StopReason
import `in`.onpy.lightview.engine.pipeline.Stage
import `in`.onpy.lightview.engine.pipeline.StageRunner
import `in`.onpy.lightview.engine.source.MediaKind
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.ReadPattern
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.SourceFile
import `in`.onpy.lightview.engine.source.check
import `in`.onpy.lightview.engine.store.KeptStore
import `in`.onpy.lightview.engine.work.Activity
import `in`.onpy.lightview.engine.work.Derivations
import `in`.onpy.lightview.engine.work.WorkAttempts
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import java.io.File
import java.nio.ByteBuffer
import java.time.Clock
import java.time.Duration
import java.util.TreeMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore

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
 */
class PreviewProcessor(
    private val catalog: CatalogDatabase,
    private val kept: KeptStore,
    private val files: PreviewFiles,
    private val codec: PreviewCodec,
    private val clock: Clock = Clock.systemUTC(),
    private val attempts: WorkAttempts = WorkAttempts(catalog, clock),
    private val activity: Activity = Activity(clock),
    private val batchSize: Long = 50,
    private val derivations: Derivations = Derivations(),
    private val masterVersion: Long = Previews.MASTER_VERSION,
    private val parallelFetches: Int = 3,
    private val maxPrefetchBytes: Int = 16 shl 20,
    prefetchMemoryBytes: Int = 48 shl 20,
    private val readDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val storage: LocalStorage = LocalStorage.Unchecked,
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
        derivations.record(catalog)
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
     * Fetches the previews of [contentKeys] again, the user's Repair: kept ones are
     * replaced once a new one is written (until then they stay), failed ones are tried
     * again; both within the daily budget.
     */
    fun again(contentKeys: Collection<String>) {
        contentKeys.chunked(CHUNK).forEach { catalog.previewQueries.masterAgain(it) }
        retryMasters(contentKeys)
    }

    fun retryMasters(contentKeys: Collection<String>) {
        for (chunk in contentKeys.chunked(CHUNK)) {
            // The catalog first: interrupted between the two, the item is as it was, since
            // a fetch mirrors a kept row back to the catalog.
            catalog.previewQueries.forgetMasters(chunk)
            kept.forgetFailures(chunk)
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
                content.name,
                content.content_key,
                content.orientation,
                content.size,
            )
        return fetchNow(item, sources(item.sourceId))?.let(OpenedMaster::SourceFailed) ?: keptMaster(item.contentKey)!!
    }

    /**
     * Fetches [item] on this thread for the viewer, or waits for a fetch of it already
     * under way. Null once its master is kept (or found undecodable), otherwise why the
     * read failed.
     */
    private fun fetchNow(item: MasterItem, source: MediaSource): SourceError? {
        while (true) {
            val claim = claim(item.contentKey)
            if (claim == null) {
                inProgress[item.contentKey]?.await()
                // That fetch failed when nothing is kept: try it here.
                if (keptMaster(item.contentKey) != null) return null
                continue
            }
            try {
                val plan = planOf(item) as? Stage.Plan.Read ?: return null
                val work = activity.start(Activity.Stage.Opening, item.assetId, item.name)
                return when (val fetched = runner.read(plan, source, work)) {
                    is Stage.Fetched.Failed -> {
                        work.finish(Activity.Outcome.Failed, fetched.detail ?: fetched.error.name)
                        fetched.error
                    }

                    is Stage.Fetched.Got -> {
                        val (shown, detail) = stage.shown(fetched.keep())
                        work.finish(shown, detail)
                        null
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
        val row = kept.master(contentKey) ?: return null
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
        val name: String,
        val contentKey: String,
        val orientation: Long?,
        val size: Long,
    )

    /** How one item's master ended, when it did not fail. */
    private sealed interface Fetched {
        class Kept(val bytesRead: Long) : Fetched

        data object AlreadyKept : Fetched

        data object Undecodable : Fetched
    }

    /** A download to make: [item]'s original, of [kind], with the header blocks already kept. */
    private class MasterRead(val item: MasterItem, val kind: MediaKind, val keptBlocks: TreeMap<Long, ByteArray>)

    private val runner = StageRunner(attempts, activity, storage, parallelFetches, readDispatcher)

    private val stage =
        object : Stage<MasterItem, Fetched> {
            override val attempts = WorkAttempts.Stage.Master
            override val activity = Activity.Stage.Preview

            override fun about(item: MasterItem) = Stage.About(item.contentKey, item.assetId, item.name)

            override fun plan(item: MasterItem) = planOf(item)

            override fun claim(item: MasterItem): Boolean = claim(item.contentKey) != null

            override fun release(item: MasterItem) {
                // The runner releases each claim once, and only its own: the entry is this run's.
                inProgress.remove(item.contentKey)?.countDown()
            }

            override fun shown(result: Fetched) =
                if (result == Fetched.Undecodable) {
                    Activity.Outcome.Failed to "This phone can't decode it"
                } else {
                    Activity.Outcome.Done to null
                }
        }

    /**
     * Downloads up to [parallelFetches] originals at once through the [StageRunner];
     * claims, budget checks and recording stay on the caller's coroutine, in the items'
     * order. An item another fetch holds is left for that fetch to record.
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
        val outdated = kept.outdatedFailures(derivations.decoder)
        val ignored = outdated.chunked(CHUNK).flatMap { catalog.workQueries.ignoredMasters(it).executeAsList() }.toSet()
        retryMasters(outdated - ignored)
        var report = MasterReport()
        val run =
            runner.run(stage, pending, { sources(it.sourceId) }, budget, shouldContinue) { fetched ->
                report =
                    when (fetched) {
                        null -> {
                            report.copy(skipped = report.skipped + 1)
                        }

                        is Fetched.Kept -> {
                            report.copy(
                                kept = report.kept + 1,
                                bytesRead =
                                    report.bytesRead + fetched.bytesRead,
                            )
                        }

                        Fetched.AlreadyKept -> {
                            report.copy(alreadyKept = report.alreadyKept + 1)
                        }

                        Fetched.Undecodable -> {
                            report.copy(undecodable = report.undecodable + 1)
                        }
                    }
                onProgress(report)
            }
        return report.copy(stop = run.stop)
    }

    /**
     * Whether [item] needs a download, and of about how many bytes. Mirrors a master kept
     * before the catalog knew.
     */
    private fun planOf(item: MasterItem): Stage.Plan<Fetched> {
        val existing = kept.master(item.contentKey)
        // A kept row whose file is gone (app data partly cleared) is fetched again, and so
        // is one the user asked for again.
        val again = catalog.previewQueries.isMasterAgain(item.contentKey).executeAsOne()
        if (existing != null && !again && (existing.failure != null || files.master(item.contentKey).isFile)) {
            // Kept before the catalog knew (a rebuilt catalog): mirror it once.
            if (catalog.previewQueries
                    .stateOf(item.contentKey)
                    .executeAsOneOrNull()
                    ?.master == null
            ) {
                deriveThumbnail(item.contentKey, item.orientation)
            }
            return Stage.Plan.Ready(Fetched.AlreadyKept)
        }
        // Header blocks metadata processing kept are not downloaded again; for a video
        // they often hold the index its frame is found through.
        val keptBlocks = TreeMap(kept.blocks(item.contentKey))
        val read = MasterRead(item, MediaKind.fromDb(item.kind), keptBlocks)
        // A photo is read whole; a video as far as its frame needs, usually within the cap,
        // and a read past it grows the reservation while today has room.
        val unkept = (item.size - keptBlocks.values.sumOf { it.size.toLong() }).coerceAtLeast(0)
        val expected = if (read.kind == MediaKind.Video) minOf(unkept, VIDEO_RESERVATION_BYTES) else unkept
        return Stage.Plan.Read(expected) { source, work -> download(read, source, work) }
    }

    /** Reads the original and makes its master; touches no database, so downloads can run side by side. */
    private fun download(read: MasterRead, source: MediaSource, work: Activity.Work): Stage.Fetched<Fetched> {
        val result =
            when (read.kind) {
                MediaKind.Image -> photoMaster(read, source, work)
                MediaKind.Video -> streamedMaster(read, source, work)
            }
        if (result !is MasterResult.SourceFailed) work.mark("decoded")
        val bytesRead = work.bytesRead
        return when (result) {
            is MasterResult.SourceFailed -> Stage.Fetched.Failed(result.error, result.detail)
            is MasterResult.Undecodable -> Stage.Fetched.Got { undecodable(read.item, result.reason, bytesRead) }
            is MasterResult.Encoded -> Stage.Fetched.Got { keptMaster(read.item, result.image, bytesRead) }
        }
    }

    /**
     * A photo's master: from its embedded full-size preview when it has one, reading
     * only that range; otherwise from the whole photo, read into memory in one range per
     * gap between kept blocks, or streamed when larger than [maxPrefetchBytes]. [source]
     * is already metered within the read's reservation.
     */
    private fun photoMaster(step: MasterRead, source: MediaSource, work: Activity.Work): MasterResult {
        source.open(step.item.locator, ReadPattern.Ranges).use { opened ->
            work.mark("open")
            val file = BlockFile(opened.size, step.keptBlocks, HOLD_BYTES, passLargeReads = true) { opened }
            LargePreview.read(file)?.let { jpeg ->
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

    private fun streamedMaster(step: MasterRead, source: MediaSource, work: Activity.Work): MasterResult =
        source.open(step.item.locator, ReadPattern.Sequential).use { opened ->
            work.mark("open")
            val file = BlockFile(opened.size, step.keptBlocks, HOLD_BYTES, passLargeReads = true) { opened }
            if (step.kind == MediaKind.Image) {
                work.expect(work.bytesRead + file.size - step.keptBlocks.values.sumOf { it.size })
            }
            codec.master(MasterInput.Original(file, step.kind))
        }

    /** Keeps and records a download's master; on the caller's coroutine. */
    private fun keptMaster(item: MasterItem, image: EncodedImage, bytesRead: Long): Fetched {
        // The file first, replacing any old one in one rename; the request is done before
        // the row, so a crash between them never downloads it twice.
        files.write(files.master(item.contentKey), image.bytes)
        catalog.previewQueries.masterAgainDone(item.contentKey)
        keep(item.contentKey, image, bytesRead, failure = null)
        attempts.finish(WorkAttempts.Stage.Master, item.contentKey, item.assetId)
        deriveThumbnail(item.contentKey, item.orientation, masterWebp = image.bytes)
        return Fetched.Kept(bytesRead)
    }

    /** Records that no master can be made from this original, with this decoder. */
    private fun undecodable(item: MasterItem, reason: String, bytesRead: Long): Fetched {
        attempts.finish(WorkAttempts.Stage.Master, item.contentKey, item.assetId)
        // Asked for again, but undecodable now: the master kept before stays (it cost a
        // download), and the catalog never stopped saying so.
        if (catalog.previewQueries.isMasterAgain(item.contentKey).executeAsOne()) {
            catalog.previewQueries.masterAgainDone(item.contentKey)
            return Fetched.Undecodable
        }
        keep(item.contentKey, image = null, bytesRead, failure = reason)
        catalog.previewQueries.setMaster(item.contentKey, MASTER_UNDECODABLE)
        return Fetched.Undecodable
    }

    private fun keep(contentKey: String, image: EncodedImage?, bytesRead: Long, failure: String?) {
        kept.putMaster(
            Master(
                content_key = contentKey,
                master_version = masterVersion,
                width = image?.width?.toLong(),
                height = image?.height?.toLong(),
                bytes = image?.bytes?.size?.toLong(),
                source_bytes_read = bytesRead,
                created_at = clock.millis(),
                failure = failure,
                decoder_version = derivations.decoder,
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
        val master = kept.master(contentKey)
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
        val new = tier?.let { files.thumbnail(contentKey, it, derivations.thumbnails) }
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
                    derivations.thumbnails,
                    plan.tier,
                    rendered?.image?.width?.toLong(),
                    rendered?.image?.height?.toLong(),
                    // ThumbHash is no longer made; the column goes with the next catalog squash.
                    null,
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
                    files.write(files.thumbnail(contentKey, tier, derivations.thumbnails), it.image.bytes)
                }
            }
        }

    /** The embedded preview's bytes, from kept header blocks only; null when there are none. */
    private fun embeddedPreview(contentKey: String, orientation: Long?): ThumbnailInput.Embedded? {
        val dump = kept.dump(contentKey) ?: return null
        val preview = EmbeddedPreview.locate(RawTags.decode(dump.tags)) ?: return null
        val first = preview.offset / CRYPT_BLOCK_SIZE
        val last = (preview.offset + preview.length - 1) / CRYPT_BLOCK_SIZE
        val blocks = kept.blocks(contentKey, first, last)
        // Dumps from extractor 2 predate keeping these bytes; the item waits for re-extraction.
        if (blocks.size.toLong() != last - first + 1) return null
        val bytes = ByteArray(preview.length)
        var written = 0
        for ((index, data) in blocks) {
            val blockStart = index * CRYPT_BLOCK_SIZE
            val from = maxOf(preview.offset - blockStart, 0).toInt()
            val n = minOf(data.size - from, preview.length - written)
            if (n <= 0) return null
            System.arraycopy(data, from, bytes, written, n)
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

    companion object {
        /** A 543 MB test video's frame took under 1 MB; a few times that covers an index at the far end. */
        const val VIDEO_RESERVATION_BYTES = 8L shl 20

        /** Keys per `IN` list, well under SQLite's variable limit. */
        const val CHUNK = 500
        const val MASTER_KEPT = "kept"
        const val MASTER_UNDECODABLE = "undecodable"

        const val HOLD_BYTES = 4 shl 20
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
