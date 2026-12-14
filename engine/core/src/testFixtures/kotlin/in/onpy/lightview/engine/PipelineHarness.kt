// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine

import `in`.onpy.lightview.engine.budget.DownloadBudget
import `in`.onpy.lightview.engine.derived.db.DerivedDatabase
import `in`.onpy.lightview.engine.library.Issues
import `in`.onpy.lightview.engine.metadata.GeoPoint
import `in`.onpy.lightview.engine.metadata.MetadataProcessor
import `in`.onpy.lightview.engine.metadata.StopReason
import `in`.onpy.lightview.engine.metadata.testJpeg
import `in`.onpy.lightview.engine.ml.Analysis
import `in`.onpy.lightview.engine.ml.DerivedStore
import `in`.onpy.lightview.engine.ml.FakePixelDecoder
import `in`.onpy.lightview.engine.ml.FakeRuntime
import `in`.onpy.lightview.engine.ml.Int8Vector
import `in`.onpy.lightview.engine.ml.ModelCatalog
import `in`.onpy.lightview.engine.ml.ModelPack
import `in`.onpy.lightview.engine.ml.ModelRuntime
import `in`.onpy.lightview.engine.ml.Models
import `in`.onpy.lightview.engine.ml.People
import `in`.onpy.lightview.engine.ml.PeopleMode
import `in`.onpy.lightview.engine.ml.PhoneLoad
import `in`.onpy.lightview.engine.ml.PhoneOriginals
import `in`.onpy.lightview.engine.ml.PixelDecoder
import `in`.onpy.lightview.engine.ml.Pixels
import `in`.onpy.lightview.engine.ml.Towers
import `in`.onpy.lightview.engine.ml.fakeCatalog
import `in`.onpy.lightview.engine.ml.testDerived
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
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * For behaviour tests that must outlive the pipeline's restructuring: when its classes
 * change, only this file changes.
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
    val derived: DerivedDatabase = testDerived(),
    val models: Models = Models(Files.createTempDirectory("models").toFile(), fakeCatalog()),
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

    data class ThumbnailResult(val fromPreviews: Int, val fromEmbedded: Int)

    fun rebuilt(): PipelineHarness =
        PipelineHarness(source, TestCatalog(), kept, user, codec, clock, files, derived, models)

    val store: DerivedStore by lazy { DerivedStore(derived, catalog.db, clock) }

    val choices: UserData by lazy { UserData(user, catalog.db, clock).also { it.syncMirror() } }

    val people: People by lazy { People(store, catalog.db, choices.people, models = fakeCatalog()) }

    fun faces(decoder: PixelDecoder, who: Map<String, FloatArray>): (Pixels) -> FloatArray? {
        val byPixels =
            who.entries.associate { (locator, vector) ->
                decoder.decode(files.master(contentKey(locator)), 0)!!.rgb.toList() to vector
            }
        return { byPixels[it.rgb.toList()] }
    }

    /** A new instance each time, as after a crash, so attempts left open count. */
    fun analysis(
        runtime: ModelRuntime = FakeRuntime(),
        decoder: PixelDecoder = FakePixelDecoder(),
        tuning: Tuning = Tuning(),
        plans: ModelCatalog = fakeCatalog(),
        batch: Int = Analysis.BATCH,
        unloadable: (ModelPack, String) -> Unit = { pack, reason -> models.markBrokenIfDamaged(pack, reason) },
        phone: PhoneLoad = PhoneLoad.Idle,
        mode: PeopleMode = PeopleMode.Standard,
        towers: Towers = Towers(),
        originals: PhoneOriginals = PhoneOriginals.NONE,
    ): Analysis =
        Analysis(
            catalog.db,
            store,
            plans,
            models,
            runtime,
            decoder,
            files,
            WorkAttempts(catalog.db, clock),
            tuning.activity,
            clock,
            unloadable,
            phone = phone,
            batch = batch,
            mode = { mode },
            towers = towers,
            originals = originals,
        )

    suspend fun list(from: MediaSource = source): ScanReport = Scanner(catalog.db, clock).scan(catalog.sourceId, from)

    suspend fun readDetails(
        from: MediaSource = source,
        budget: DownloadBudget? = null,
        tuning: Tuning = Tuning(),
        leave: Set<String> = emptySet(),
    ): PassResult =
        readDetails(
            catalog,
            from,
            kept,
            catalog.userData(user),
            budget = budget,
            clock = clock,
            tuning = tuning,
            leave = leave,
        )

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
        Issues(
            catalog.db,
            kept,
            choices,
            files,
            WorkAttempts(catalog.db, clock).maxAttempts,
            previews(tuning)::retryMasters,
        ) {}

    fun maintenance(tuning: Tuning = Tuning(), window: Long? = null) =
        Maintenance(
            catalog.db,
            kept,
            files,
            tuning.derivations,
            previews(tuning)::again,
            { window },
            clock,
            hidesFolders = { UserData(user, catalog.db, clock).hidesFolders() },
            forgetAnalysis = store::forget,
            archivedBefore = { UserData(user, catalog.db, clock).archivedBefore(it) },
            unignore = { UserData(user, catalog.db, clock).unignore(it) },
        )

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

    suspend fun openPreview(locator: String, from: MediaSource = source, tuning: Tuning = Tuning()): OpenedMaster =
        previews(tuning).openMaster(
            catalog.db.previewQueries
                .contentOf(catalog.assetAt(locator)!!.id)
                .executeAsOne(),
            from,
        )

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
    leave: Set<String> = emptySet(),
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
        ).process(sourceId, from, budget, leave)
    return PipelineHarness.PassResult(
        done = report.processed,
        failed = report.skipped,
        stop = report.stop,
        unreadable = report.unreadable,
    )
}

/** [contentKey]'s vector in the active image set. */
fun PipelineHarness.imageVector(contentKey: String): FloatArray? {
    val set = store.activeImageSet() ?: return null
    return derived.derivedQueries
        .imageVectorsOfSet(set.encoder.value, set.version)
        .executeAsList()
        .firstOrNull { it.content_key == contentKey }
        ?.let { Int8Vector.decode(it.vector, it.scale.toFloat()) }
}
