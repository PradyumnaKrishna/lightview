// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine

import `in`.onpy.lightview.engine.budget.DownloadBudget
import `in`.onpy.lightview.engine.library.Issues
import `in`.onpy.lightview.engine.metadata.GeoPoint
import `in`.onpy.lightview.engine.metadata.MetadataProcessor
import `in`.onpy.lightview.engine.metadata.StopReason
import `in`.onpy.lightview.engine.metadata.testJpeg
import `in`.onpy.lightview.engine.pipeline.Maintenance
import `in`.onpy.lightview.engine.preview.FakeCodec
import `in`.onpy.lightview.engine.preview.OpenedMaster
import `in`.onpy.lightview.engine.preview.PreviewCodec
import `in`.onpy.lightview.engine.preview.PreviewFiles
import `in`.onpy.lightview.engine.preview.PreviewProcessor
import `in`.onpy.lightview.engine.scan.ScanReport
import `in`.onpy.lightview.engine.scan.Scanner
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.store.KeptStore
import `in`.onpy.lightview.engine.user.UserData
import `in`.onpy.lightview.engine.user.db.UserDatabase
import `in`.onpy.lightview.engine.work.Activity
import `in`.onpy.lightview.engine.work.Derivations
import `in`.onpy.lightview.engine.work.WorkAttempts
import java.io.File
import java.nio.file.Files
import java.time.Clock
import java.time.Duration
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Drives the pipeline as the engine does, for behaviour tests that must outlive its
 * restructuring (such as merging the processors into one stage runner).
 *
 * Tests say what happens (list, read details, fetch previews, derive thumbnails, open an
 * item) and assert outcomes and read counts, never which class did the work. When the
 * pipeline's classes change, only this file changes.
 *
 * The kept store, the user's choices and the preview files outlive [rebuilt], which
 * gives a fresh catalog over them, as a catalog rebuild does on a device.
 */
class PipelineHarness(
    val source: FakeMediaSource = FakeMediaSource(),
    val catalog: TestCatalog = TestCatalog(),
    val kept: KeptStore = testKept(),
    val user: UserDatabase = testUser(),
    val codec: PreviewCodec = FakeCodec(),
    val clock: MutableClock = MutableClock(),
    val files: PreviewFiles =
        Files.createTempDirectory("previews").toFile().let {
            PreviewFiles(File(it, "masters"), File(it, "thumbs"))
        },
) {
    data class Tuning(
        val derivations: Derivations = Derivations(),
        val parallel: Int? = null,
        val maxPrefetchBytes: Int = 16 shl 20,
        val prefetchMemoryBytes: Int = 48 shl 20,
        val activity: Activity = Activity(),
    )

    data class PassResult(
        val done: Int,
        val failed: Int,
        val stop: StopReason,
        val unreadable: Int = 0,
        val alreadyDone: Int = 0,
        val undecodable: Int = 0,
        val bytesRead: Long = 0,
    )

    /** What deriving thumbnails used. */
    data class ThumbnailResult(val fromPreviews: Int, val fromEmbedded: Int)

    /** A fresh catalog over the same kept store, choices, previews and source. */
    fun rebuilt(): PipelineHarness = PipelineHarness(source, TestCatalog(), kept, user, codec, clock, files)

    suspend fun list(from: MediaSource = source): ScanReport = Scanner(catalog.db, clock).scan(catalog.sourceId, from)

    /** Reads the details of every file that needs them. */
    suspend fun readDetails(
        from: MediaSource = source,
        budget: DownloadBudget? = null,
        tuning: Tuning = Tuning(),
    ): PassResult =
        readDetails(catalog, from, kept, catalog.userData(user), budget = budget, clock = clock, tuning = tuning)

    suspend fun fetchPreviews(
        from: MediaSource = source,
        budget: DownloadBudget? = null,
        since: Long = Long.MIN_VALUE,
        tuning: Tuning = Tuning(),
    ): PassResult {
        val report = previews(tuning).fetchMasters(catalog.sourceId, from, budget, since = since)
        return PassResult(
            done = report.kept,
            failed = report.skipped,
            stop = report.stop,
            alreadyDone = report.alreadyKept,
            undecodable = report.undecodable,
            bytesRead = report.bytesRead,
        )
    }

    fun deriveThumbnails(tuning: Tuning = Tuning()): ThumbnailResult {
        val report = previews(tuning).deriveThumbnails(catalog.sourceId)
        return ThumbnailResult(fromPreviews = report.fromMasters, fromEmbedded = report.fromEmbedded)
    }

    fun issues(tuning: Tuning = Tuning()) =
        Issues(catalog.db, kept, files, WorkAttempts(catalog.db, clock).maxAttempts, previews(tuning)::retryMasters) {}

    fun maintenance(tuning: Tuning = Tuning(), window: Long? = null) =
        Maintenance(catalog.db, kept, files, tuning.derivations, previews(tuning)::again, { window }, clock)

    suspend fun indexed(vararg names: String) {
        for ((i, name) in names.withIndex()) source.put(name, testJpeg("2025:07:${10 + i} 10:00:00"))
        list()
        readDetails()
        fetchPreviews()
        deriveThumbnails()
    }

    fun contentKey(locator: String): String =
        catalog.db.previewQueries
            .contentKeysOf(listOf(catalog.assetAt(locator)!!.id))
            .executeAsOne()

    /** Opens [locator]'s preview for the viewer: a user's read, never limited by the budget. */
    fun openPreview(locator: String, from: MediaSource = source, tuning: Tuning = Tuning()): OpenedMaster =
        previews(tuning).openMaster(catalog.assetAt(locator)!!.id) { from }

    // One processor per tuning, as the engine keeps one: calls with the same tuning share its claims.
    private val previewsByTuning = mutableMapOf<Tuning, PreviewProcessor>()

    private fun previews(tuning: Tuning) = previewsByTuning.getOrPut(tuning) { previewProcessor(tuning) }

    private fun previewProcessor(tuning: Tuning) =
        PreviewProcessor(
            catalog.db,
            kept,
            files,
            codec,
            clock = clock,
            activity = tuning.activity,
            derivations = tuning.derivations,
            parallelFetches = tuning.parallel ?: 3,
            maxPrefetchBytes = tuning.maxPrefetchBytes,
            prefetchMemoryBytes = tuning.prefetchMemoryBytes,
        )
}

/** Every test that reads details goes through here or [PipelineHarness], so restructuring changes one place. */
suspend fun readDetails(
    catalog: TestCatalog,
    from: MediaSource,
    kept: KeptStore = testKept(),
    user: UserData = catalog.userData(),
    zoneAt: (GeoPoint) -> ZoneId? = noZones,
    sourceId: Long = catalog.sourceId,
    budget: DownloadBudget? = null,
    clock: Clock = Clock.systemUTC(),
    deviceZone: ZoneId = ZoneOffset.UTC,
    tuning: PipelineHarness.Tuning = PipelineHarness.Tuning(),
): PipelineHarness.PassResult {
    val report =
        MetadataProcessor(
            catalog.db,
            kept,
            user,
            zoneAt,
            clock = clock,
            deviceZone = deviceZone,
            derivations = tuning.derivations,
            parallelReads = tuning.parallel ?: 4,
        ).process(sourceId, from, budget)
    return PipelineHarness.PassResult(
        done = report.processed,
        failed = report.skipped,
        stop = report.stop,
        unreadable = report.unreadable,
    )
}
