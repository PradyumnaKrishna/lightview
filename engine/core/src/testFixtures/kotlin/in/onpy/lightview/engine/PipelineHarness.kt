// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine

import `in`.onpy.lightview.engine.browse.FakePhoneMedia
import `in`.onpy.lightview.engine.common.MemoryPreference
import `in`.onpy.lightview.engine.data.choices.Choices
import `in`.onpy.lightview.engine.data.choices.testChoices
import `in`.onpy.lightview.engine.data.db.LocalStorage
import `in`.onpy.lightview.engine.data.kept.KeptStore
import `in`.onpy.lightview.engine.data.kept.PreviewFiles
import `in`.onpy.lightview.engine.derived.db.DerivedDatabase
import `in`.onpy.lightview.engine.library.LibraryWork
import `in`.onpy.lightview.engine.library.details.MetadataProcessor
import `in`.onpy.lightview.engine.library.folders.testFolders
import `in`.onpy.lightview.engine.library.previews.KeptMasters
import `in`.onpy.lightview.engine.library.previews.MasterReader
import `in`.onpy.lightview.engine.library.previews.Masters
import `in`.onpy.lightview.engine.library.previews.OpenedMaster
import `in`.onpy.lightview.engine.library.previews.Thumbnails
import `in`.onpy.lightview.engine.library.scan.ScanReport
import `in`.onpy.lightview.engine.library.scan.Scanner
import `in`.onpy.lightview.engine.library.scan.SweepGuard
import `in`.onpy.lightview.engine.library.tidy.ArchivedPreviews
import `in`.onpy.lightview.engine.library.tidy.Repairs
import `in`.onpy.lightview.engine.library.tidy.Retention
import `in`.onpy.lightview.engine.media.preview.FakeCodec
import `in`.onpy.lightview.engine.media.preview.PreviewCodec
import `in`.onpy.lightview.engine.media.tags.GeoPoint
import `in`.onpy.lightview.engine.media.tags.testJpeg
import `in`.onpy.lightview.engine.models.FakePixelDecoder
import `in`.onpy.lightview.engine.models.FakeRuntime
import `in`.onpy.lightview.engine.models.ModelPack
import `in`.onpy.lightview.engine.models.ModelRuntime
import `in`.onpy.lightview.engine.models.Models
import `in`.onpy.lightview.engine.models.PhoneOriginals
import `in`.onpy.lightview.engine.models.PixelDecoder
import `in`.onpy.lightview.engine.models.Pixels
import `in`.onpy.lightview.engine.models.testDerived
import `in`.onpy.lightview.engine.smart.SmartPreferences
import `in`.onpy.lightview.engine.smart.analysis.Analysis
import `in`.onpy.lightview.engine.smart.analysis.AnalysisPlans
import `in`.onpy.lightview.engine.smart.analysis.FaceQuality
import `in`.onpy.lightview.engine.smart.analysis.PeopleMode
import `in`.onpy.lightview.engine.smart.analysis.PhoneLoad
import `in`.onpy.lightview.engine.smart.analysis.PhotoPixels
import `in`.onpy.lightview.engine.smart.analysis.Towers
import `in`.onpy.lightview.engine.smart.analysis.fakePlans
import `in`.onpy.lightview.engine.smart.derived.DerivedStore
import `in`.onpy.lightview.engine.smart.people.People
import `in`.onpy.lightview.engine.smart.people.PersonSummary
import `in`.onpy.lightview.engine.smart.people.peopleNow
import `in`.onpy.lightview.engine.source.FakeMediaSource
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.PhoneSource
import `in`.onpy.lightview.engine.system.health.Issues
import `in`.onpy.lightview.engine.user.db.UserDatabase
import `in`.onpy.lightview.engine.work.Activity
import `in`.onpy.lightview.engine.work.Derivations
import `in`.onpy.lightview.engine.work.FakeWorkRequests
import `in`.onpy.lightview.engine.work.OwnerReadGate
import `in`.onpy.lightview.engine.work.StageRunner
import `in`.onpy.lightview.engine.work.StopReason
import `in`.onpy.lightview.engine.work.WorkAttempts
import `in`.onpy.lightview.engine.work.WorkRequests
import `in`.onpy.lightview.engine.work.budget.DownloadBudget
import kotlinx.coroutines.Dispatchers
import java.io.File
import java.nio.file.Files
import java.time.Clock
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * For behaviour tests that must outlive the pipeline's restructuring: when its classes
 * change, only this file changes.
 */
class PipelineHarness internal constructor(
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
    val plans: AnalysisPlans = fakePlans(),
    internal val models: Models = Models(Files.createTempDirectory("models").toFile(), plans.catalog.packs),
) {
    data class Tuning(
        val derivations: Derivations = Derivations(),
        val parallel: Int? = null,
        val maxPrefetchBytes: Int = 16 shl 20,
        val prefetchMemoryBytes: Int = 48 shl 20,
        val activity: Activity = Activity(Clock.systemUTC()),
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
        PipelineHarness(source, TestCatalog(), kept, user, codec, clock, files, derived, plans, models)

    internal val store: DerivedStore by lazy { DerivedStore(derived, catalog.db, clock) }

    val choices: Choices by lazy { testChoices(user, catalog.db, clock).also { it.syncMirror() } }

    val people: People by lazy { People(store, catalog.db, choices.people, plans, NoFaceImages) }

    fun regrouped(): Boolean = people.regrouping.refresh()

    fun peopleList(): List<PersonSummary> = catalog.db.peopleNow()

    fun faces(decoder: PixelDecoder, who: Map<String, FloatArray>): (Pixels) -> FloatArray? {
        val byPixels =
            who.entries.associate { (locator, vector) ->
                decoder.decode(files.master(contentKey(locator)), 0)!!.rgb.toList() to vector
            }
        return { byPixels[it.rgb.toList()] }
    }

    /** A new instance each time, as after a crash, so attempts left open count. */
    internal fun analysis(
        runtime: ModelRuntime = FakeRuntime(),
        decoder: PixelDecoder = FakePixelDecoder(),
        tuning: Tuning = Tuning(),
        plans: AnalysisPlans = this.plans,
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
            pixels(decoder, originals, tuning),
            WorkAttempts(catalog.db, clock),
            tuning.activity,
            clock,
            unloadable,
            phone = phone,
            batch = batch,
            prefs = MemoryPreference(SmartPreferences(peopleMode = mode)),
            towers = towers,
        )

    internal fun pixels(
        decoder: PixelDecoder = FakePixelDecoder(),
        originals: PhoneOriginals = PhoneOriginals.NONE,
        tuning: Tuning = Tuning(),
    ): PhotoPixels {
        val keptMasters = previews(tuning).keptMasters
        return PhotoPixels(keptMasters::keptMaster, { keptMasters.again(listOf(it)) }, decoder, originals, catalog.db)
    }

    suspend fun list(from: MediaSource = source, sourceId: Long = catalog.sourceId): ScanReport =
        Scanner(catalog.db, clock).scan(sourceId, from)

    suspend fun readDetails(
        from: MediaSource = source,
        budget: DownloadBudget? = null,
        tuning: Tuning = Tuning(),
        leave: Set<String> = emptySet(),
        sourceId: Long = catalog.sourceId,
    ): PassResult =
        readDetails(
            catalog,
            from,
            kept,
            catalog.choices(user),
            sourceId = sourceId,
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
        val report = previews(tuning).masters.fetchMasters(catalog.sourceId, from, budget, since = since)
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
        val report = previews(tuning).thumbnails.deriveThumbnails(catalog.sourceId)
        return ThumbnailResult(fromPreviews = report.fromMasters, fromEmbedded = report.fromEmbedded)
    }

    fun issues(tuning: Tuning = Tuning(), work: WorkRequests = FakeWorkRequests()) =
        Issues(
            catalog.db,
            kept,
            choices.problems,
            files,
            WorkAttempts(catalog.db, clock).maxAttempts,
            previews(tuning).keptMasters::retryMasters,
            work,
        )

    internal fun retention(): Retention {
        val choices = testChoices(user, catalog.db, clock)
        return Retention(catalog.db, kept, files, choices.folders, choices.problems, store::forget, clock)
    }

    internal fun archived() =
        ArchivedPreviews(catalog.db, kept, files, testChoices(user, catalog.db, clock).marks, clock)

    fun repairs(work: WorkRequests = FakeWorkRequests(), tuning: Tuning = Tuning()) =
        Repairs(catalog.db, kept, previews(tuning).keptMasters, store::forget, work, tuning.derivations)

    fun masters(tuning: Tuning = Tuning()): Masters = previews(tuning).masters

    /** No daily limit; each folder is read from [source] unless its kind is in [others]. */
    internal fun libraryWork(
        others: Map<String, MediaSource> = emptyMap(),
        previewsSince: () -> Long = { Long.MIN_VALUE },
    ) = LibraryWork(
        catalog.db,
        testFolders(catalog.db, choices.folders, extra = { kind, _ -> others[kind] ?: source }).sources,
        OwnerReadGate(),
        DownloadBudget(catalog.db, null, clock),
        clock,
        previewsSince = previewsSince,
        storagePaused = {},
    )

    suspend fun indexed(vararg names: String) {
        for ((i, name) in names.withIndex()) source.put(name, testJpeg("2025:07:${10 + i} 10:00:00"))
        list()
        readDetails()
        fetchPreviews()
        deriveThumbnails()
    }

    /** The phone's own photos, holding [name], walked in full: the phone folder's ID and the file's asset ID. */
    suspend fun onPhone(media: FakePhoneMedia = FakePhoneMedia(), name: String = "b.jpg"): Pair<Long, String> {
        val db = catalog.db
        val phoneId =
            db.transactionWithResult {
                db.librarySourceQueries.insert("phone", "", "phone", 1)
                db.librarySourceQueries.lastInsertedId().executeAsOne()
            }
        val id = media.add("DCIM/Camera", name, testJpeg("2025:07:15 09:30:00"))
        Scanner(db, sweepGuard = SweepGuard.PROBES_ONLY).scan(phoneId, PhoneSource(media))
        return phoneId to
            db.assetQueries
                .forLocator(phoneId, id.toString())
                .executeAsOne()
                .id
    }

    fun contentKey(locator: String): String =
        catalog.db.previewQueries
            .contentKeysOf(listOf(catalog.assetAt(locator)!!.id))
            .executeAsOne()

    suspend fun openPreview(locator: String, from: MediaSource = source, tuning: Tuning = Tuning()): OpenedMaster =
        previews(tuning).masters.openMaster(
            catalog.db.previewQueries
                .contentOf(catalog.assetAt(locator)!!.id)
                .executeAsOne(),
            from,
        )

    private class PreviewSet(val thumbnails: Thumbnails, val keptMasters: KeptMasters, val masters: Masters)

    // One set per tuning, as the engine keeps one: calls with the same tuning share its claims.
    private val previewsByTuning = mutableMapOf<Tuning, PreviewSet>()

    private fun previews(tuning: Tuning) =
        previewsByTuning.getOrPut(tuning) {
            val attempts = WorkAttempts(catalog.db, clock)
            val thumbnails = Thumbnails(catalog.db, kept, files, codec, LocalStorage.Unchecked, tuning.derivations)
            val keptMasters = KeptMasters(catalog.db, kept, files, thumbnails, attempts, clock, tuning.derivations)
            val parallel = tuning.parallel ?: Masters.PARALLEL
            val masters =
                Masters(
                    catalog.db,
                    keptMasters,
                    MasterReader(codec, tuning.maxPrefetchBytes, tuning.prefetchMemoryBytes),
                    StageRunner(attempts, tuning.activity, LocalStorage.Unchecked, parallel, Dispatchers.IO),
                    tuning.activity,
                    clock,
                )
            PreviewSet(thumbnails, keptMasters, masters)
        }
}

/** Every test that reads details goes through here or [PipelineHarness], so restructuring changes one place. */
suspend fun readDetails(
    catalog: TestCatalog,
    from: MediaSource,
    kept: KeptStore = testKept(),
    user: Choices = catalog.choices(),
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
            user.marks,
            zoneAt,
            clock = clock,
            deviceZone = { deviceZone },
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
    val set = store.images.activeSet() ?: return null
    return derived.derivedQueries
        .imageVectorsOfSet(set.encoder.value, set.version)
        .executeAsList()
        .firstOrNull { it.content_key == contentKey }
        ?.let { decode(it.vector, it.scale.toFloat()) }
}

/** [contentKey]'s faces under the active comparer, as stored. */
internal fun PipelineHarness.facesOf(contentKey: String): List<DerivedStore.Face> {
    val comparer = store.activeComparer() ?: return emptyList()
    return derived.derivedQueries.facesOf(comparer.value, contentKey).executeAsList().map {
        DerivedStore.Face(
            it.x0.toInt(),
            it.y0.toInt(),
            it.x1.toInt(),
            it.y1.toInt(),
            it.keypoints.split(',').map(String::toInt),
            decode(it.vector, it.scale.toFloat()),
            FaceQuality(
                it.size.toInt(),
                it.score.toFloat(),
                it.sharpness.toFloat(),
                it.yaw.toFloat(),
                it.pitch.toFloat(),
                it.norm?.toFloat(),
            ),
        )
    }
}

private fun decode(bytes: ByteArray, scale: Float): FloatArray = FloatArray(bytes.size) { bytes[it] * scale }
