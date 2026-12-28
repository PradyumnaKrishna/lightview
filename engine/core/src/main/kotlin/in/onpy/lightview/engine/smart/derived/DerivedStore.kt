// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.derived

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.common.Logger
import `in`.onpy.lightview.engine.data.identity.FaceBox
import `in`.onpy.lightview.engine.derived.db.BoxesOf
import `in`.onpy.lightview.engine.derived.db.DerivedDatabase
import `in`.onpy.lightview.engine.derived.db.EmbeddedFaces
import `in`.onpy.lightview.engine.library.previews.MASTER_KEPT
import `in`.onpy.lightview.engine.models.AnalysisKind
import `in`.onpy.lightview.engine.models.ModelKey
import `in`.onpy.lightview.engine.models.iou
import `in`.onpy.lightview.engine.smart.analysis.FaceProfile
import `in`.onpy.lightview.engine.smart.analysis.FaceQuality
import `in`.onpy.lightview.engine.smart.analysis.Faces
import `in`.onpy.lightview.engine.smart.analysis.ImageSet
import `in`.onpy.lightview.engine.smart.analysis.PassId
import `in`.onpy.lightview.engine.smart.derived.DerivedStore.Face
import `in`.onpy.lightview.engine.smart.people.FaceGraph
import `in`.onpy.lightview.engine.smart.people.FaceGroups
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.ref.SoftReference
import java.time.Clock
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Owns these invariants:
 * - The catalog's mirror (`analysis_state`) never claims more than `derived.db` holds: results are
 *   written there first and forgotten there last, so a process dying in between leaves those photos due. It may
 *   claim less, as Tidy drops the state of content no file holds: [AnalysisState.recall] puts it back once a file does.
 * - Nothing forgotten comes back: [record] and [forget] share one lock, and [record] drops results for a
 *   removed component, a deleted photo or a preview being replaced.
 * - A photo's faces are one pass's whole set. Faces found again keep their IDs.
 * - Every vector's neighbour list matches the vectors kept, per comparer ([FaceGraph]). A poor face keeps its box and
 *   quality but no vector, as it is never grouped.
 * - Image vectors are read from one [ImageSet] at a time; another becomes active only once complete
 *   ([ImageVectorStore.switch]).
 *
 * Three locks, taken in this order and never the other way: the store's monitor ([locked] and its `@Synchronized`
 * members), for its writes, the snapshot and the comparer and image set switches; [ImageVectorStore]'s own, so a
 * search never waits behind [record]; and [ImageVectorStore.Vectors]' monitor. [keep] and the store's reads take none.
 *
 * Rows are keyed by the kept content key, which outlives catalog rebuilds.
 */
internal class DerivedStore(
    private val derived: DerivedDatabase,
    private val catalog: CatalogDatabase,
    private val clock: Clock,
    private val log: Logger = Logger.None,
) {
    private val q = derived.derivedQueries
    private val graph = FaceGraphStore(derived, log)
    val facesChanges: StateFlow<Long> = graph.changes.asStateFlow()
    internal val images = ImageVectorStore(q, catalog, this)
    internal val looks = FaceLooks(q, this)
    val state = AnalysisState(catalog, derived, this)
    val poorVectors = PoorVectors()

    fun dropCaches() {
        graph.clear()
        images.drop()
    }

    sealed interface Result {
        val kind: AnalysisKind

        data class Faces(val faces: List<Face>, val finder: ModelKey, val comparer: ModelKey) : Result {
            override val kind = AnalysisKind.Faces
        }

        data class Image(val vector: UnitVector, val set: ImageSet) : Result {
            override val kind = AnalysisKind.Image
        }

        /** [set] is the image set a failed image pass leaves without the photo. */
        data class Failed(override val kind: AnalysisKind, val detail: String, val set: ImageSet? = null) : Result
    }

    /**
     * Box in thousandths of the upright master, so the same face has the same box on any device and model.
     */
    data class Face(
        val x0: Int,
        val y0: Int,
        val x1: Int,
        val y1: Int,
        val vector: FloatArray,
        val quality: FaceQuality,
    ) {
        companion object {
            const val THOUSANDTHS = FaceBox.SCALE
        }

        init {
            require(listOf(x0, y0, x1, y1).all { it in 0..THOUSANDTHS } && x0 <= x1 && y0 <= y1) { "Bad box" }
        }
    }

    /** For whoever writes the Analysis stage's targets or removes a component, so neither interleaves with [record]. */
    fun <T> locked(block: () -> T): T = synchronized(this) { block() }

    data class Record(val contentKey: String, val pass: PassId, val derivation: String, val result: Result)

    @Synchronized
    fun record(all: List<Record>): Int {
        val targets = catalog.analysisQueries.analysisTargets().executeAsList()
        val current = targets.map { it.pass to it.derivation }.toSet()
        val keys = all.map { it.contentKey }.distinct().chunked(CHUNK)
        // A preview being replaced (a repair) is analysed again once the new one is kept.
        val replaced = keys.flatMapTo(HashSet()) { catalog.analysisQueries.replacedAmong(it).executeAsList() }
        val masters = keys.flatMapTo(HashSet()) { catalog.previewQueries.masterAmong(it, MASTER_KEPT).executeAsList() }
        val originals = keys.flatMapTo(HashSet()) { catalog.previewQueries.onPhoneAmong(it).executeAsList() }
        val records =
            all.filter {
                (it.pass.value to it.derivation) in current &&
                    it.contentKey !in replaced &&
                    (it.contentKey in masters || it.contentKey in originals)
            }
        if (records.isEmpty()) return 0
        val now = clock.millis()
        val restated = HashMap<String, MutableList<Long>>()
        var facesChanged = false
        val encoded = HashMap<String, Pair<ByteArray, Float>>()
        derived.transaction {
            for (record in records) {
                val (key, pass, derivation, result) = record
                when (result) {
                    is Result.Faces -> {
                        q.startGrouping(result.comparer.value)
                        if (writeFaces(key, result, restated)) facesChanged = true
                    }

                    is Result.Image -> {
                        val (encoder, version) = result.set
                        q.startImageSet(encoder.value, version)
                        val (bytes, scale) = Int8Vector.encode(result.vector.values).also { encoded[key] = it }
                        q.putImageVector(key, encoder.value, version, bytes, scale.toDouble())
                    }

                    is Result.Failed -> {
                        result.set?.let { q.dropImageVector(key, it.encoder.value, it.version) }
                    }
                }
                q.putAnalysis(key, pass.value, derivation, if (result is Result.Failed) FAILED else DONE, now)
            }
            // Their vectors changed: their lists are made again (FaceGraph).
            restated.forEach { (comparer, ids) -> ids.chunked(CHUNK).forEach { q.dropNear(comparer, it) } }
        }
        images.applied(records, encoded)
        catalog.transaction {
            records.forEach {
                catalog.analysisQueries.putAnalysisState(it.contentKey, it.pass.value, it.derivation)
            }
        }
        graph.update(restated, facesChanged)
        return records.size
    }

    /**
     * A face found again (boxes overlapping enough) keeps its ID, so its group outlives a new model or
     * pre-processing.
     *
     * @return whether the photo's faces changed, which the lists don't show for a face without a vector.
     */
    private fun writeFaces(key: String, found: Result.Faces, restated: HashMap<String, MutableList<Long>>): Boolean {
        val before = q.boxesOf(key).executeAsList()
        val again = foundAgain(found.faces, before)
        for ((i, f) in found.faces.withIndex()) {
            val quality = f.quality
            val id = again[i]
            val norm = checkNotNull(quality.norm).toDouble()
            val poor = quality.poor
            // The photo was read again, perhaps from another preview.
            id?.let(q::dropFaceLook)
            q.putFace(
                id,
                key,
                f.x0.toLong(),
                f.y0.toLong(),
                f.x1.toLong(),
                f.y1.toLong(),
                quality.score.toDouble(),
                quality.size.toLong(),
                quality.sharpness.toDouble(),
                quality.yaw.toDouble(),
                quality.pitch.toDouble(),
                found.finder.value,
                norm.takeIf { poor },
            )
            if (poor) {
                id?.let { q.dropFaceVector(it, found.comparer.value) }
                continue
            }
            val (bytes, scale) = Int8Vector.encode(f.vector)
            q.putFaceVector(
                id ?: q.lastFaceId().executeAsOne(),
                found.comparer.value,
                bytes,
                scale.toDouble(),
                norm,
            )
        }
        val kept = again.values.toSet()
        restated.getOrPut(found.comparer.value) { mutableListOf() } += kept
        val gone = before.map { it.id }.filterNot { it in kept }
        if (gone.isNotEmpty()) {
            q.comparersOfFaces(gone).executeAsList().forEach { c -> restated.getOrPut(c) { mutableListOf() } }
            gone.forEach(::removeFace)
        }
        return found.faces.isNotEmpty() || gone.isNotEmpty()
    }

    private fun removeFace(id: Long) {
        q.dropFace(id)
        q.dropFaceVectors(id)
        q.dropFaceNear(id)
        q.dropGroup(id)
    }

    /** [FaceQuality.norm] is null until a comparer embeds it. */
    data class FaceRow(
        val id: Long,
        val contentKey: String,
        val x0: Int,
        val y0: Int,
        val x1: Int,
        val y1: Int,
        val quality: FaceQuality,
    ) {
        /** Null when it is too small to have a box in thousandths. */
        val box: FaceBox? get() = if (x0 < x1 && y0 < y1) FaceBox(x0, y0, x1, y1) else null
    }

    /** The comparer People groups with; null until any face was embedded. */
    fun activeComparer(): ModelKey? = q.activeComparer().executeAsOneOrNull()?.let(::ModelKey)

    /** A poor face on a photo analysed with [comparer] lacks nothing: it keeps no vector. */
    fun facesLacking(comparer: ModelKey): Int = q.facesLacking(comparer.value).executeAsOne().toInt()

    fun faceCount(): Int = q.faceCount().executeAsOne().toInt()

    /**
     * All or nothing: [comparer] becomes active only once no target pass of its kind has a photo open and
     * every face lacking its vector is on a photo finished for it, so an empty catalog being rebuilt
     * isn't taken for a finished one. Returns whether [comparer] is active.
     *
     * [fallback] takes over while an active [comparer] lacks most faces' vectors, so People isn't left
     * empty.
     */
    @Synchronized
    fun switchComparer(comparer: ModelKey, fallback: ModelKey? = null): Boolean {
        val active = activeComparer() ?: return true
        if (active == comparer) {
            if (fallback == null || fallback == comparer) return true
            val lacking = facesLacking(comparer)
            if (lacking * 2 <= faceCount() || facesLacking(fallback) >= lacking || complete(comparer)) return true
            make(fallback)
            return false
        }
        if (!complete(comparer)) return false
        make(comparer)
        return true
    }

    private fun make(comparer: ModelKey) {
        q.switchComparer(comparer.value)
        graph.changes.value++
    }

    private fun complete(comparer: ModelKey): Boolean {
        val analysis = catalog.analysisQueries
        if (!analysis.anyTargetWith(comparer.value).executeAsOne()) return false
        val everyFind = !analysis.anyFindTargetWithout(comparer.value).executeAsOne()
        if (everyFind && facesLacking(comparer) == 0) return true
        if (analysis.openOfKindWith(comparer.value).executeAsList().isNotEmpty()) return false
        return finishedFor(catalog, comparer, q.contentLacking(comparer.value).executeAsList())
    }

    /** Call holding [locked]. */
    @Synchronized
    fun dropComparersBut(kept: Set<ModelKey>) {
        val active = activeComparer()
        q
            .comparers()
            .executeAsList()
            .map(::ModelKey)
            .filter { it != active && it !in kept }
            .forEach(::dropComparer)
    }

    /** Also forgets the compare rows that made them, so its pass is due everywhere should it come back. */
    @Synchronized
    fun dropComparer(comparer: ModelKey) {
        require(comparer != activeComparer()) { "${comparer.value} is the active comparer" }
        catalog.analysisQueries.forgetAnalysisPassWith(PassId.Faces.value, comparer.value)
        derived.transaction {
            q.dropComparerVectors(comparer.value)
            q.dropComparerNear(comparer.value)
            q.forgetPassWith(PassId.Faces.value, comparer.value)
        }
        graph.drop(comparer)
    }

    fun faceRows(): List<FaceRow> =
        activeComparer()
            ?.let { comparer ->
                q.faceRows(comparer.value).executeAsList().map {
                    FaceRow(
                        it.id,
                        it.content_key,
                        it.x0.toInt(),
                        it.y0.toInt(),
                        it.x1.toInt(),
                        it.y1.toInt(),
                        quality(it.size, it.score, it.sharpness, it.yaw, it.pitch, it.norm),
                    )
                }
            }.orEmpty()

    class Snapshot(
        val comparer: ModelKey?,
        val rows: List<FaceRow>,
        val lists: Map<Long, FaceGraph.Near>,
        val vectors: FaceGraph.Vectors,
    )

    @Synchronized
    fun faces(): Snapshot =
        activeComparer()?.let { graph.snapshot(it, faceRows()) }
            ?: Snapshot(null, emptyList(), emptyMap(), FaceGraph.Vectors(LongArray(0), emptyList(), FloatArray(0)))

    fun grouping(): FaceGroups.Grouping =
        FaceGroups.Grouping(
            q.groups().executeAsList().associate { it.face_id to it.group_id },
            q.nextGroup().executeAsOneOrNull() ?: 1,
        )

    fun keep(before: FaceGroups.Grouping, grouping: FaceGroups.Grouping) {
        if (before == grouping) return
        derived.transaction {
            before.placed.keys.forEach { if (it !in grouping.placed) q.dropGroup(it) }
            grouping.placed.forEach { (face, group) ->
                if (before.placed[face] != group) q.putGroup(face, group)
            }
            if (before.nextId != grouping.nextId) q.setNextGroup(grouping.nextId)
        }
    }

    /** Drops every analysis attempt, of any kind: attempts are per photo. */
    @Synchronized
    fun forget(kind: AnalysisKind) {
        val passes = PassId.entries.filter { it.kind == kind }.map { it.value }
        catalog.transaction {
            catalog.analysisQueries.dropAnalysisTargetsOfKind(kind.dbValue)
            catalog.analysisQueries.dropAnalysisAttempts()
        }
        derived.transaction {
            q.forgetPasses(passes)
            when (kind) {
                AnalysisKind.Faces -> {
                    q.forgetFaces()
                    q.forgetFaceVectors()
                    q.forgetNear()
                    q.forgetGroups()
                    graph.clear()
                    graph.changes.value++
                }

                AnalysisKind.Image -> {
                    q.forgetImageVectors()
                    q.forgetImageState()
                }
            }
        }
        if (kind == AnalysisKind.Image) images.forgotten()
        catalog.analysisQueries.forgetAnalysisPasses(passes)
    }

    @Synchronized
    fun forget(contentKeys: Collection<String>) {
        val before = faceCount()
        for (chunk in contentKeys.chunked(CHUNK)) {
            catalog.analysisQueries.forgetAnalysisContent(chunk)
            derived.transaction {
                q.forgetContentAnalysis(chunk)
                q.forgetContentFaceVectors(chunk)
                q.forgetContentNear(chunk)
                q.forgetContentGroups(chunk)
                q.forgetContentLooks(chunk)
                q.forgetContentFaces(chunk)
                q.forgetContentImageVector(chunk)
            }
        }
        images.removed(contentKeys)
        graph.update(facesChanged = faceCount() != before)
    }

    /** Call when the engine opens: refills the mirror after a catalog rebuild, or a `derived.db` made anew. */
    @Synchronized
    fun mirror() {
        if (q.comparers().executeAsList().any { !q.nearInStep(it).executeAsOne() }) graph.update()
        state.refill()
    }

    /** What versions up to 0.9.3 kept of poor faces. */
    inner class PoorVectors {
        /** Whether any is left. */
        fun any(): Boolean = left && kept().isNotEmpty().also { left = it }

        /** [record] writes none, so once none is left this process needn't read every face for them again. */
        @Volatile
        private var left = true

        /**
         * Takes poor faces' vectors and their place in others' neighbour lists; their boxes and quality stay. All in one
         * transaction, as lists out of step with the vectors would be made again on the way to start. Compares every list
         * that held one with every face, so run it on the charger.
         */
        fun drop() = locked(::dropNow)

        private fun dropNow() {
            if (!left) return
            val poor = kept()
            val active = activeComparer()?.value
            try {
                derived.transaction {
                    // The active comparer's norm is the one to stay.
                    poor.sortedBy { it.comparer == active }.forEach {
                        q.setFaceNorm(it.norm, it.face_id)
                        q.dropFaceVector(it.face_id, it.comparer)
                    }
                    if (poor.isNotEmpty()) graph.update()
                }
            } catch (e: Throwable) {
                // Changed ahead of the transaction, which kept none of it.
                graph.clear()
                throw e
            }
            left = false
        }

        private fun kept(): List<EmbeddedFaces> =
            q.embeddedFaces().executeAsList().filter {
                quality(it.size, it.score, it.sharpness, it.yaw, it.pitch, it.norm).poor
            }
    }
}

/** The catalog's mirror of what `derived.db` holds an analysis of; [store]'s lock guards its writes. */
internal class AnalysisState(
    private val catalog: CatalogDatabase,
    derived: DerivedDatabase,
    private val store: DerivedStore,
) {
    private val q = derived.derivedQueries

    /** Under the store's lock, unless the mirror already claims some of what is held, and no more. */
    fun refill() {
        val held = q.analysisCount().executeAsOne()
        if (catalog.analysisQueries.analysisStateCount().executeAsOne() in 1..held) return
        val rows = q.analyses().executeAsList()
        catalog.transaction {
            catalog.analysisQueries.clearAnalysisState()
            rows.forEach { catalog.analysisQueries.putAnalysisState(it.content_key, it.pass, it.derivation) }
        }
    }

    /**
     * Puts back the state of those of [contentKeys] analysed by [pass] under [derivation] before, as for a folder
     * added again.
     *
     * @return how many, none of them due any more.
     */
    fun recall(pass: PassId, derivation: String, contentKeys: List<String>): Int =
        store.locked {
            val held = contentKeys.chunked(CHUNK).flatMap { q.heldAmong(pass.value, derivation, it).executeAsList() }
            if (held.isNotEmpty()) {
                catalog.transaction {
                    held.forEach { catalog.analysisQueries.putAnalysisState(it, pass.value, derivation) }
                }
            }
            held.size
        }
}

/** Each comparer's neighbour lists, changed only under the store's monitor; [changes] and [clear] take none. */
private class FaceGraphStore(private val derived: DerivedDatabase, private val log: Logger) {
    private val q = derived.derivedQueries
    val changes = MutableStateFlow(0L)

    /** Kept between batches so each reads only its new faces; soft, so a phone short of memory drops them. */
    private val graphs = ConcurrentHashMap<String, SoftReference<Graph>>()

    private class Graph(val vectors: HashMap<Long, Pair<ByteArray, Float>>, val lists: HashMap<Long, FaceGraph.Near>)

    fun update(
        restated: Map<String, Collection<Long>> =
            (q.comparers().executeAsList() + graphs.keys).associateWith { emptyList() },
        facesChanged: Boolean = false,
    ) {
        var changed = facesChanged
        for ((comparer, ids) in restated) {
            if (update(comparer, ids)) changed = true
        }
        if (changed) changes.value++
    }

    private fun update(comparer: String, restated: Collection<Long>): Boolean {
        val started = System.nanoTime()
        val kept = graphs[comparer]?.get() ?: Graph(stored(comparer), HashMap(lists(comparer)))
        // The cached lists change before they are stored, so after any failure they no longer
        // match the database: the next update starts from what is stored.
        try {
            restated.forEach {
                kept.vectors.remove(it)
                kept.lists.remove(it)
            }
            val ids = q.vectorIds(comparer).executeAsList()
            val present = ids.toHashSet()
            kept.vectors.keys.retainAll(present)
            val missing = ids.filter { it !in kept.vectors }
            missing.chunked(CHUNK).forEach { chunk ->
                q.vectorsOf(comparer, chunk).executeAsList().forEach {
                    kept.vectors[it.face_id] = it.vector to it.scale.toFloat()
                }
            }
            val (changed, gone) = FaceGraph.update(kept.lists, kept.vectors.toVectors())
            graphs[comparer] = SoftReference(kept)
            if (changed.isEmpty() && gone.isEmpty()) return false
            derived.transaction {
                gone.chunked(CHUNK).forEach { q.dropNear(comparer, it) }
                changed.forEach { q.putNear(it, comparer, kept.lists.getValue(it).encode()) }
            }
            log.debug(
                "people: neighbours $comparer ${missing.size} new of ${ids.size} faces " +
                    "${(System.nanoTime() - started) / 1_000_000}ms",
            )
            return true
        } catch (e: Throwable) {
            graphs.remove(comparer)
            throw e
        }
    }

    private fun lists(comparer: String): Map<Long, FaceGraph.Near> =
        q.nearLists(comparer).executeAsList().associate { it.face_id to FaceGraph.Near.decode(it.near) }

    private fun stored(comparer: String): HashMap<Long, Pair<ByteArray, Float>> =
        q.faceVectors(comparer).executeAsList().associateTo(HashMap()) {
            it.face_id to (it.vector to it.scale.toFloat())
        }

    fun snapshot(comparer: ModelKey, rows: List<DerivedStore.FaceRow>): DerivedStore.Snapshot {
        val graph = graphs[comparer.value]?.get()
        return DerivedStore.Snapshot(
            comparer,
            rows,
            // A copy: the next update changes the cached map in place.
            graph?.lists?.let(::HashMap) ?: lists(comparer.value),
            (graph?.vectors ?: stored(comparer.value)).toVectors(),
        )
    }

    fun drop(comparer: ModelKey) {
        graphs.remove(comparer.value)
    }

    fun clear() = graphs.clear()
}

/** Keys per `IN` list, well under SQLite's variable limit. */
private const val CHUNK = 500
private const val DONE = "done"
private const val FAILED = "failed"

/**
 * Whether none of [lacking] will still get [model]'s vector. Content no file holds, as a folder removed leaves, gets
 * none, but a catalog being rebuilt doesn't know its files yet: such content counts only once every file is known.
 */
internal fun finishedFor(catalog: CatalogDatabase, model: ModelKey, lacking: List<String>): Boolean {
    val analysis = catalog.analysisQueries
    val rest = lacking.chunked(CHUNK).flatMap { it - analysis.finishedWith(model.value, it).executeAsList().toSet() }
    return rest.isEmpty() ||
        (
            catalog.previewQueries.everyFileKnown().executeAsOne() &&
                rest.chunked(CHUNK).all { analysis.heldByFiles(it).executeAsList().isEmpty() }
        )
}

/** Each old face is used once, the best overlaps first. */
private fun foundAgain(found: List<Face>, before: List<BoxesOf>): Map<Int, Long> {
    val old = before.map { floatArrayOf(it.x0.toFloat(), it.y0.toFloat(), it.x1.toFloat(), it.y1.toFloat()) }
    val pairs =
        found.indices.flatMap { i ->
            val f = found[i]
            val box = floatArrayOf(f.x0.toFloat(), f.y0.toFloat(), f.x1.toFloat(), f.y1.toFloat())
            before.indices.map { b -> Triple(i, before[b].id, iou(box, old[b])) }
        }
    val out = HashMap<Int, Long>()
    val used = HashSet<Long>()
    for ((i, id, iou) in pairs.sortedWith(
        compareByDescending<Triple<Int, Long, Float>> {
            it.third
        }.thenBy { it.second },
    )) {
        if (iou < Faces.SAME_FACE) break
        if (i in out || id in used) continue
        out[i] = id
        used += id
    }
    return out
}

/** Never grouped, so it keeps no vector. */
private val FaceQuality.poor: Boolean get() = tier(FaceProfile.DEFAULT) == FaceQuality.Tier.Poor

private fun quality(size: Long, score: Double, sharpness: Double, yaw: Double, pitch: Double, norm: Double?) =
    FaceQuality(size.toInt(), score.toFloat(), sharpness.toFloat(), yaw.toFloat(), pitch.toFloat(), norm?.toFloat())

private fun Map<Long, Pair<ByteArray, Float>>.toVectors(): FaceGraph.Vectors {
    val ids = keys.sorted()
    val bytes = ids.map { getValue(it).first }
    return FaceGraph.Vectors(ids.toLongArray(), bytes, FloatArray(ids.size) { getValue(ids[it]).second })
}

/** One signed byte per value and one scale: a quarter of the space of floats, moving cosines by well under 0.01. */
internal object Int8Vector {
    fun encode(vector: FloatArray): Pair<ByteArray, Float> {
        val largest = vector.maxOfOrNull { abs(it) } ?: 0f
        if (largest == 0f) return ByteArray(vector.size) to 0f
        val scale = largest / MAX
        return ByteArray(vector.size) { (vector[it] / scale).roundToInt().coerceIn(-MAX, MAX).toByte() } to scale
    }

    @Suppress("NOTHING_TO_INLINE")
    inline fun dot(a: ByteArray, b: ByteArray): Int {
        var sum = 0
        for (d in a.indices) sum += a[d] * b[d]
        return sum
    }

    @Suppress("NOTHING_TO_INLINE")
    inline fun dot(a: ByteArray, b: FloatArray): Float {
        var sum = 0f
        for (d in a.indices) sum += a[d] * b[d]
        return sum
    }

    private const val MAX = 127
}

/** A vector of length one, so a cosine with another is their dot product. */
@JvmInline
internal value class UnitVector private constructor(val values: FloatArray) {
    companion object {
        /** [raw] scaled to length one, with the length it had; null for a zero, infinite or NaN vector. */
        fun of(raw: FloatArray): Pair<UnitVector, Float>? {
            val norm = sqrt(raw.fold(0.0) { s, x -> s + x * x }).toFloat()
            if (!(norm > 0f) || !norm.isFinite()) return null
            val values = FloatArray(raw.size) { raw[it] / norm }
            return if (values.all(Float::isFinite)) UnitVector(values) to norm else null
        }
    }
}
