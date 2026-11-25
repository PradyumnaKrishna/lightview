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
                                        is PassRunner.Result.Kept -> {
                                            DerivedStore.Record(item.content_key, target.derivation, outcome.result)
                                        }

                                        is PassRunner.Result.Unloadable -> {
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

    /** Analyses [contentKey]'s master for [target], with the ports a slice holds open. */
    private fun analyse(target: Target, contentKey: String, ports: Ports): PassRunner.Result {
        val master = files.master(contentKey)
        val photo = { longSide: Int -> ports.decode(master, longSide) }
        val pack = target.installed.pack
        return when (target.kind) {
            AnalysisKind.Faces -> {
                val detector = ports.detector(target).orElse { return PassRunner.Result.Unloadable(it.detail) }
                val embedder = ports.embedder(target).orElse { return PassRunner.Result.Unloadable(it.detail) }
                PassRunner.faces(pack, detector, embedder, photo)
            }

            AnalysisKind.Image -> {
                val encoder = ports.encoder(target).orElse { return PassRunner.Result.Unloadable(it.detail) }
                PassRunner.image(pack, encoder, photo)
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

        const val BATCH = 32
    }
}
