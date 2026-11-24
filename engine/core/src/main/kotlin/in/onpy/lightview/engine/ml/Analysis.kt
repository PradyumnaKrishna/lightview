// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.pipeline.Pipeline
import `in`.onpy.lightview.engine.pipeline.StageId
import `in`.onpy.lightview.engine.preview.PreviewFiles
import `in`.onpy.lightview.engine.work.Activity
import `in`.onpy.lightview.engine.work.Derivations
import `in`.onpy.lightview.engine.work.WorkAttempts
import java.io.File
import java.time.Clock
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * The pipeline's Analysis stage ([StageId.Analysis]): finds faces and image vectors in
 * kept masters, for each component that is on, and keeps them in `derived.db`.
 *
 * - **Reads kept masters only:** it never downloads. A photo is due
 *   for a kind when its master is kept and its result for that kind is missing or was
 *   derived from anything but the current [target][ModelPack.derivation]: another pack,
 *   pack version or pre-processing version ([Derivations.faces], [Derivations.image]). A
 *   bump therefore re-derives everything from kept masters with no Drive reads.
 * - **Targets** are the kinds whose component is installed and whose roles the [runtime]
 *   runs, less any held back in this process; they are written to the catalog before
 *   work, as other stages record theirs, and only when they changed.
 * - **Batches** of [batch] photos, newest first, kept in one transaction each: a stop
 *   loses at most the batch in hand, which is due again.
 * - **Outcomes, not retries, for photos:** a master that won't decode, or that a model
 *   refuses or answers with nonsense (non-finite values, a vector per face missing), is
 *   recorded as failed for that derivation and not tried again until it changes.
 *   **Attempts are for crashes:** each photo's attempt is counted before its models run, so
 *   a photo that keeps killing the process is set aside after [WorkAttempts.maxAttempts].
 * - **A model that won't load or run** stops its kind for this process, and [unloadable]
 *   hears it (which marks the component broken when its files are damaged); the other
 *   kinds go on.
 * - Ports are opened when a slice first needs them and closed as it ends.
 *
 * Hidden photos are analysed like any other: hiding them from people and search is the
 * queries' job.
 *
 * @param unloadable hears a component whose model won't load or run, with why
 *   ([SmartFeatures.unloadable]).
 */
class Analysis(
    private val catalog: CatalogDatabase,
    private val store: DerivedStore,
    private val models: Models,
    private val runtime: ModelRuntime,
    private val decoder: PixelDecoder,
    private val files: PreviewFiles,
    private val attempts: WorkAttempts,
    private val activity: Activity,
    private val clock: Clock,
    private val unloadable: (Component, String) -> Unit,
    private val derivations: Derivations = Derivations(),
    private val batch: Int = BATCH,
) : Pipeline.Stage {
    override val id = StageId.Analysis

    /** A kind to analyse for: its component's installed files, and the derivation results must have. */
    private class Target(val kind: AnalysisKind, val installed: Models.State.On, val derivation: String)

    /**
     * Kinds whose model wouldn't load or run in this process, with the install that failed:
     * tried again by the next process, or once downloaded again.
     */
    private val heldBack = ConcurrentHashMap<AnalysisKind, Long>()

    /**
     * What is left, counting photos waiting out a backoff, but only while one is due now:
     * with every photo waiting, there is nothing a run could do, and [later] brings the stage
     * back when the first backoff ends (no job is queued to find nothing).
     */
    override suspend fun pending(): Pipeline.Pending? {
        if (recordTargets().isEmpty()) return null
        if (!catalog.analysisQueries.anyDueForAnalysis(clock.millis()).executeAsOne()) return null
        val left =
            catalog.analysisQueries
                .analysisLeft()
                .executeAsOne()
                .toInt()
        return if (left > 0) Pipeline.Pending(left) else null
    }

    override suspend fun later(): Instant? =
        catalog.analysisQueries
            .analysisNextAttempt(clock.millis())
            .executeAsOneOrNull()
            ?.next_at
            ?.let(Instant::ofEpochMilli)

    override suspend fun slice(keepGoing: () -> Boolean): Pipeline.Slice {
        val targets = recordTargets().toMutableMap()
        Ports(runtime, decoder).use { ports ->
            while (targets.isNotEmpty()) {
                val due = catalog.analysisQueries.dueForAnalysis(clock.millis(), batch.toLong()).executeAsList()
                if (due.isEmpty()) return Pipeline.Slice.Done
                val records = mutableListOf<DerivedStore.Record>()
                var work: Activity.Work? = null
                try {
                    for (item in due) {
                        if (!keepGoing()) return Pipeline.Slice.More
                        // One row per content, grouped from files that all have both.
                        val assetId = checkNotNull(item.asset_id)
                        attempts.begin(WorkAttempts.Stage.Analysis, item.content_key, assetId)
                        work = activity.start(Activity.Stage.Analysis, assetId, item.name.orEmpty())
                        val done = state(item.content_key)
                        val results =
                            targets.values
                                .filter { done[it.kind] != it.derivation }
                                .mapNotNull { target ->
                                    when (val outcome = analyse(target, item.content_key, ports)) {
                                        is Analysed.Kept -> {
                                            DerivedStore.Record(item.content_key, target.derivation, outcome.result)
                                        }

                                        is Analysed.Unloadable -> {
                                            holdBack(target, outcome.detail)
                                            targets -= target.kind
                                            null
                                        }
                                    }
                                }
                        records += results
                        // The models are done with it: its attempt is closed now, not with the batch,
                        // so a crash on a later photo counts against that photo alone. Results not
                        // kept yet are only due again.
                        attempts.finish(WorkAttempts.Stage.Analysis, item.content_key, assetId)
                        val failed = results.any { it.result is DerivedStore.Result.Failed }
                        work.finish(if (failed) Activity.Outcome.Failed else Activity.Outcome.Done)
                    }
                } finally {
                    // Stopped part-way by a failure of the code's own: the photo stays counted.
                    work?.finish(Activity.Outcome.Stopped)
                    store.record(records)
                }
                // Nothing kept from a whole batch: what is due can't be analysed now, and looking again would spin.
                if (records.isEmpty()) return Pipeline.Slice.Done
            }
        }
        return Pipeline.Slice.Done
    }

    /** What [contentKey]'s analysis was derived from, by kind. */
    private fun state(contentKey: String): Map<AnalysisKind, String> =
        catalog.analysisQueries
            .analysisStateOf(contentKey)
            .executeAsList()
            .mapNotNull { row -> AnalysisKind.of(row.kind)?.let { it to row.derivation } }
            .toMap()

    /** How analysing one photo for one kind went. */
    private sealed interface Analysed {
        /** A result to keep, a failure of the photo's own included. */
        data class Kept(val result: DerivedStore.Result) : Analysed

        /** The model won't load or run ([detail]): no photo can be analysed with it. */
        data class Unloadable(val detail: String) : Analysed
    }

    /** Analyses [contentKey]'s master for [target]. */
    private fun analyse(target: Target, contentKey: String, ports: Ports): Analysed {
        val master = files.master(contentKey)
        val failed = { detail: String -> Analysed.Kept(DerivedStore.Result.Failed(target.kind, detail)) }
        val pack = target.installed.pack
        return when (target.kind) {
            AnalysisKind.Faces -> {
                val detector =
                    when (val r = ports.detector(target)) {
                        is Inferred.Done -> r.value
                        else -> return Analysed.Unloadable(r.detail())
                    }
                val embedder =
                    when (val r = ports.embedder(target)) {
                        is Inferred.Done -> r.value
                        else -> return Analysed.Unloadable(r.detail())
                    }
                val image =
                    ports.decode(master, pack.model(Role.FaceDetector).contract.width) ?: return failed(UNDECODABLE)
                val found =
                    when (val r = detector.detect(image)) {
                        is Inferred.Done -> r.value
                        is Inferred.InputRejected -> return failed(r.detail)
                        is Inferred.ModelBroken -> return Analysed.Unloadable(r.detail)
                    }
                if (found.isEmpty()) return Analysed.Kept(DerivedStore.Result.Faces(emptyList()))
                // Chips are cut from the whole master, not the detector's smaller input, so small
                // faces in group photos keep their detail.
                val whole = ports.decode(master, WHOLE) ?: return failed(UNDECODABLE)
                val side = pack.model(Role.FaceEmbedder).contract.width
                val template = Faces.arcface(side)
                val points = found.map { Align.pointsIn(whole, it) }
                val chips = points.map { Align.chip(whole, it, template, side) }
                val raw =
                    when (val r = embedder.embed(chips)) {
                        is Inferred.Done -> r.value
                        is Inferred.InputRejected -> return failed(r.detail)
                        is Inferred.ModelBroken -> return Analysed.Unloadable(r.detail)
                    }
                if (raw.size != found.size) return failed("${raw.size} vectors for ${found.size} faces")
                val faces =
                    found.indices.map { i ->
                        val norm = sqrt(raw[i].fold(0.0) { s, x -> s + x * x }).toFloat()
                        if (!(norm > 0f) || !norm.isFinite()) return failed(NOT_FINITE)
                        val f = found[i]
                        val size =
                            maxOf(
                                (f.right - f.left) * whole.width,
                                (f.bottom - f.top) * whole.height,
                            ).roundToInt()
                        val quality = FaceQuality.of(points[i], template, size, f.score, chips[i], norm)
                        stored(f, FloatArray(raw[i].size) { raw[i][it] / norm }, quality) ?: return failed(NOT_FINITE)
                    }
                Analysed.Kept(DerivedStore.Result.Faces(faces))
            }

            AnalysisKind.Image -> {
                val encoder =
                    when (val r = ports.encoder(target)) {
                        is Inferred.Done -> r.value
                        else -> return Analysed.Unloadable(r.detail())
                    }
                val image =
                    ports.decode(master, pack.model(Role.ImageEncoder).contract.width) ?: return failed(UNDECODABLE)
                when (val r = encoder.encode(image)) {
                    is Inferred.Done -> {
                        val finite = r.value.all(Float::isFinite)
                        if (finite) Analysed.Kept(DerivedStore.Result.Image(r.value)) else failed(NOT_FINITE)
                    }

                    is Inferred.InputRejected -> {
                        failed(r.detail)
                    }

                    is Inferred.ModelBroken -> {
                        Analysed.Unloadable(r.detail)
                    }
                }
            }
        }
    }

    /**
     * The kinds to analyse for now, written to the catalog when they differ from what it
     * holds, so the due queries see them. A kind whose derivation changed (a new pack or
     * pre-processing) starts afresh: attempts a crash left under the old one say nothing.
     */
    private fun recordTargets(): Map<AnalysisKind, Target> =
        // Under the store's lock: a component removed meanwhile can't get its target back.
        store.locked { recordTargetsNow() }

    private fun recordTargetsNow(): Map<AnalysisKind, Target> {
        val targets =
            Component.entries
                .mapNotNull { component ->
                    val installed = models.state(component) as? Models.State.On ?: return@mapNotNull null
                    val kind = component.analysis
                    if (heldBack[kind] == installed.installedAt ||
                        !runtime.roles.containsAll(installed.pack.models.map { it.role })
                    ) {
                        return@mapNotNull null
                    }
                    Target(kind, installed, installed.pack.derivation(prep(kind)))
                }.associateBy { it.kind }
        val wanted = targets.values.associate { it.kind.dbValue to it.derivation }
        val held =
            catalog.analysisQueries
                .analysisTargets()
                .executeAsList()
                .associate { it.kind to it.derivation }
        if (wanted != held) {
            catalog.transaction {
                AnalysisKind.entries.forEach { kind ->
                    wanted[kind.dbValue]?.let { catalog.analysisQueries.setAnalysisTarget(kind.dbValue, it) }
                        ?: catalog.analysisQueries.dropAnalysisTarget(kind.dbValue)
                }
                if (wanted.any { (kind, derivation) -> held[kind] != null && held[kind] != derivation }) {
                    catalog.analysisQueries.dropAnalysisAttempts()
                }
            }
        }
        return targets
    }

    /** Stops [target]'s kind for this process, and says so ([unloadable]). */
    private fun holdBack(target: Target, detail: String) {
        heldBack[target.kind] = target.installed.installedAt
        catalog.analysisQueries.dropAnalysisTarget(target.kind.dbValue)
        unloadable(target.installed.pack.component, detail)
    }

    private fun prep(kind: AnalysisKind): Long =
        when (kind) {
            AnalysisKind.Faces -> derivations.faces
            AnalysisKind.Image -> derivations.image
        }

    /**
     * [face] as kept: its box (edges in order) and keypoints in thousandths of the photo,
     * with its unit [vector] and [quality]; null when a value isn't a number.
     */
    private fun stored(face: DetectedFace, vector: FloatArray, quality: FaceQuality): DerivedStore.Face? {
        val values =
            listOf(face.left, face.top, face.right, face.bottom, face.score) +
                face.keypoints.flatMap { listOf(it.x, it.y) }
        val measures = listOf(quality.sharpness, quality.yaw, quality.pitch)
        if (!(values + measures).all(Float::isFinite) || !vector.all(Float::isFinite)) return null

        fun t(v: Float) = (v * DerivedStore.Face.THOUSANDTHS).roundToInt().coerceIn(0, DerivedStore.Face.THOUSANDTHS)
        return DerivedStore.Face(
            t(minOf(face.left, face.right)),
            t(minOf(face.top, face.bottom)),
            t(maxOf(face.left, face.right)),
            t(maxOf(face.top, face.bottom)),
            face.keypoints.flatMap { listOf(t(it.x), t(it.y)) },
            vector,
            quality,
        )
    }

    /**
     * The ports a slice opened, each once, and the photo it last decoded at each size, so
     * two kinds wanting the same size decode it once.
     */
    private class Ports(private val runtime: ModelRuntime, private val decoder: PixelDecoder) : AutoCloseable {
        private val opened = mutableMapOf<Role, Inferred<ModelPort>>()
        private var decodedFrom: File? = null
        private val decoded = HashMap<Int, Pixels?>()

        fun detector(t: Target) =
            open(Role.FaceDetector) {
                runtime.faceDetector(t.installed.pack, t.installed.files.getValue(it))
            }

        fun embedder(t: Target) =
            open(Role.FaceEmbedder) {
                runtime.faceEmbedder(t.installed.pack, t.installed.files.getValue(it))
            }

        fun encoder(t: Target) =
            open(Role.ImageEncoder) {
                runtime.imageEncoder(t.installed.pack, t.installed.files.getValue(it))
            }

        fun decode(master: File, longSide: Int): Pixels? {
            if (decodedFrom != master) {
                decoded.clear()
                decodedFrom = master
            }
            return decoded.getOrPut(longSide) { decoder.decode(master, longSide) }
        }

        @Suppress("UNCHECKED_CAST")
        private fun <P : ModelPort> open(role: Role, open: (Role) -> Inferred<P>): Inferred<P> =
            opened.getOrPut(role) { open(role) } as Inferred<P>

        override fun close() {
            opened.values.forEach { (it as? Inferred.Done)?.value?.close() }
        }
    }

    companion object {
        /** Our pre-processing for faces (decoding, cropping or alignment, what is kept); see [Derivations.faces]. */
        const val FACES_VERSION = 2L

        /** Our pre-processing for image vectors; see [Derivations.image]. */
        const val IMAGE_VERSION = 1L

        /** A long side larger than any master: decoded whole. */
        private const val WHOLE = 1 shl 14

        const val BATCH = 32

        private const val UNDECODABLE = "the preview couldn't be decoded"
        private const val NOT_FINITE = "the model gave values that aren't numbers"
    }
}

/** Why an inference gave nothing; never asked of [Inferred.Done]. */
private fun Inferred<*>.detail(): String =
    when (this) {
        is Inferred.Done -> error("An inference that was done has no failure")
        is Inferred.ModelBroken -> detail
        is Inferred.InputRejected -> detail
    }
