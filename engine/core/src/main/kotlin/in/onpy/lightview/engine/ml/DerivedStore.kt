// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

import `in`.onpy.lightview.engine.catalog.db.Analysis_target
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.derived.db.BoxesOf
import `in`.onpy.lightview.engine.derived.db.DerivedDatabase
import `in`.onpy.lightview.engine.user.FaceBox
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.ref.SoftReference
import java.time.Clock
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The one API in front of `derived.db`, what the Analysis stage found in photos, and of
 * its mirror in the catalog (`analysis_state`), which says what is due.
 *
 * Owns the invariant **the mirror never claims more than `derived.db` holds**: results are
 * written to `derived.db` first, in one transaction per batch, then mirrored. A process
 * that dies between the two leaves those photos due again, and analysing them again
 * replaces their rows. A catalog rebuilt from scratch gets its mirror back from [mirror].
 *
 * Owns too **nothing forgotten comes back**: [record] and both [forget]s hold one lock,
 * and [record] keeps only results under a current target whose content still has its kept
 * master, not about to be replaced, so a batch analysed before a component was removed,
 * its photo deleted or its preview asked for again, is dropped instead of written back.
 *
 * Owns too **a photo's faces are one find pass's whole set** ([deeperOwns]): a pass restates
 * them all, keeping the IDs of faces found again, and drops the photo's compare row; a first
 * pass leaves faces a deeper pass holds.
 *
 * Owns as well **every face's neighbour list matches the faces kept** ([FaceGraph]): each
 * write or forget of faces brings the active comparer's lists up to date before it returns,
 * and [mirror] does when the engine opens, after a process that died in between.
 *
 * Rows are keyed by the kept content key, which outlives catalog rebuilds.
 */
class DerivedStore(
    private val derived: DerivedDatabase,
    private val catalog: CatalogDatabase,
    private val clock: Clock,
    /** Told how long each neighbour update took, for the log's timing lines. */
    private val timing: (String) -> Unit = {},
) {
    private val q = derived.derivedQueries

    /**
     * The faces' vectors and lists as last stored, kept between batches so each one reads only
     * its new faces; a soft reference, so a phone short of memory drops it and the next update
     * reads them again.
     */
    @Volatile
    private var graph: SoftReference<Graph>? = null

    /** Drops the cache of vectors and lists: the next update reads them again. For a phone short of memory. */
    fun dropCaches() {
        graph = null
    }

    private class Graph(
        val comparer: String,
        val vectors: HashMap<Long, Pair<ByteArray, Float>>,
        val lists: HashMap<Long, FaceGraph.Near>,
    )

    private val facesChanged = MutableStateFlow(0L)

    val facesChanges: StateFlow<Long> = facesChanged.asStateFlow()

    /** What analysing one photo for one kind gave. */
    sealed interface Result {
        val kind: AnalysisKind

        /**
         * The faces [finder] found, each embedded by [comparer], and the finder's [best] raw
         * score on the photo.
         */
        data class Faces(val faces: List<Face>, val best: Float, val finder: ModelKey, val comparer: ModelKey) :
            Result {
            override val kind = AnalysisKind.Faces
        }

        data class Image(val vector: FloatArray) : Result {
            override val kind = AnalysisKind.Image
        }

        data class Failed(override val kind: AnalysisKind, val detail: String) : Result
    }

    /**
     * A face in a photo: its box and keypoints in thousandths of the upright master's width
     * and height (0–1000), so the same face has the same box on any device and under any
     * model; the matcher's unit [vector], and its [quality] (the detector's score among it).
     */
    data class Face(
        val x0: Int,
        val y0: Int,
        val x1: Int,
        val y1: Int,
        val keypoints: List<Int>,
        val vector: FloatArray,
        val quality: FaceQuality,
    ) {
        companion object {
            const val THOUSANDTHS = FaceBox.SCALE
        }

        init {
            require(keypoints.size == DetectedFace.KEYPOINTS * 2) { "Five keypoints, x then y" }
            require(listOf(x0, y0, x1, y1).all { it in 0..THOUSANDTHS } && x0 <= x1 && y0 <= y1) { "Bad box" }
        }
    }

    /** For whoever writes the Analysis stage's targets or removes a component, so neither interleaves with [record]. */
    fun <T> locked(block: () -> T): T = synchronized(this) { block() }

    data class Record(val contentKey: String, val pass: PassId, val derivation: String, val result: Result)

    /**
     * Keeps [all] (one transaction in `derived.db`), each replacing what its photo had
     * for its pass, then mirrors them in the catalog; those no longer wanted (see the class)
     * are left out.
     *
     * @return how many were kept.
     */
    @Synchronized
    fun record(all: List<Record>): Int {
        val targets = catalog.analysisQueries.analysisTargets().executeAsList()
        val current = targets.map { it.pass to it.derivation }.toSet()
        // A preview being replaced (a repair) is analysed again once the new one is kept.
        val replaced =
            all
                .map { it.contentKey }
                .distinct()
                .chunked(CHUNK)
                .flatMap { catalog.analysisQueries.replacedAmong(it).executeAsList() }
                .toSet()
        val records =
            all.filter {
                (it.pass.value to it.derivation) in current &&
                    it.contentKey !in replaced &&
                    catalog.previewQueries
                        .stateOf(it.contentKey)
                        .executeAsOneOrNull()
                        ?.master == KEPT
            }
        if (records.isEmpty()) return 0
        val now = clock.millis()
        val restated = mutableListOf<Long>()
        val restatedContent = mutableListOf<Pair<String, PassId>>()
        derived.transaction {
            for ((key, pass, derivation, result) in records) {
                when (result) {
                    is Result.Faces -> {
                        if (!deeperOwns(key, pass, result, targets)) {
                            q.startGrouping(result.comparer.value)
                            restated += writeFaces(key, result)
                            // The passes after this one ran on a face set that is gone.
                            deeperPasses(pass).forEach { q.dropAnalysis(key, it.value) }
                            restatedContent += key to pass
                        }
                    }

                    is Result.Image -> {
                        val (bytes, scale) = Int8Vector.encode(result.vector)
                        q.putImageVector(key, bytes, scale.toDouble())
                    }

                    is Result.Failed -> {
                        if (result.kind == AnalysisKind.Image) q.dropImageVector(key)
                    }
                }
                val faces = result as? Result.Faces
                q.putAnalysis(
                    key,
                    pass.value,
                    derivation,
                    if (result is Result.Failed) FAILED else DONE,
                    now,
                    faces?.best?.toDouble(),
                    faces?.faces?.size?.toLong(),
                )
            }
            // Their vectors changed: their lists are made again (FaceGraph).
            val comparer = q.activeComparer().executeAsOneOrNull()
            if (comparer != null) restated.chunked(CHUNK).forEach { q.dropNear(comparer, it) }
        }
        catalog.transaction {
            records.forEach {
                val faces = it.result as? Result.Faces
                catalog.analysisQueries.putAnalysisState(
                    it.contentKey,
                    it.pass.value,
                    it.derivation,
                    faces?.best?.toDouble(),
                    faces?.faces?.size?.toLong(),
                )
            }
            restatedContent.forEach { (key, pass) ->
                deeperPasses(pass).forEach { catalog.analysisQueries.dropAnalysisState(key, it.value) }
            }
        }
        if (records.any { it.result.kind == AnalysisKind.Faces }) updateNeighbours(restated)
        return records.size
    }

    private fun deeperPasses(pass: PassId) = PassId.entries.filter { it.kind == AnalysisKind.Faces && it > pass }

    /**
     * A find pass writes a photo's whole face set, so a shallower finder's would undo a deeper finder's
     * faces. The deeper pass holds them only once it succeeded on the photo.
     */
    private fun deeperOwns(key: String, pass: PassId, result: Result.Faces, targets: List<Analysis_target>): Boolean {
        val deeper = targets.firstOrNull { it.after == pass.value } ?: return false
        val sent = result.faces.isNotEmpty() || deeper.gate?.let { result.best >= it } == true
        return sent && q.hasDoneAnalysis(key, deeper.pass).executeAsOne()
    }

    /**
     * Replaces [key]'s faces with [found]: a face found again (same photo, boxes overlapping
     * enough) keeps its ID, so its group outlives a new model or pre-processing.
     *
     * @return the IDs of the faces found again, whose vectors changed.
     */
    private fun writeFaces(key: String, found: Result.Faces): Collection<Long> {
        val before = q.boxesOf(key).executeAsList()
        val again = foundAgain(found.faces, before)
        for ((i, f) in found.faces.withIndex()) {
            val quality = f.quality
            val id = again[i]
            q.putFace(
                id,
                key,
                f.x0.toLong(),
                f.y0.toLong(),
                f.x1.toLong(),
                f.y1.toLong(),
                f.keypoints.joinToString(","),
                quality.score.toDouble(),
                quality.size.toLong(),
                quality.sharpness.toDouble(),
                quality.yaw.toDouble(),
                quality.pitch.toDouble(),
                found.finder.value,
            )
            if (id != null) {
                q.dropOtherVectors(id, found.comparer.value)
                q.dropOtherNear(id, found.comparer.value)
            }
            val (bytes, scale) = Int8Vector.encode(f.vector)
            q.putFaceVector(
                id ?: q.lastFaceId().executeAsOne(),
                found.comparer.value,
                bytes,
                scale.toDouble(),
                quality.norm.toDouble(),
            )
        }
        val kept = again.values.toSet()
        before.forEach { if (it.id !in kept) removeFace(it.id) }
        return kept
    }

    private fun removeFace(id: Long) {
        q.dropFace(id)
        q.dropFaceVectors(id)
        q.dropFaceNear(id)
    }

    /** A face kept, without its vector: its ID, photo, box in thousandths and quality. */
    data class FaceRow(
        val id: Long,
        val contentKey: String,
        val x0: Int,
        val y0: Int,
        val x1: Int,
        val y1: Int,
        val quality: FaceQuality,
    ) {
        /** Its box, or null when it is too small to have one in thousandths. */
        val box: FaceBox? get() = if (x0 < x1 && y0 < y1) FaceBox(x0, y0, x1, y1) else null
    }

    /** The active comparer, once any face was embedded: the one People groups with. */
    private fun activeComparer(): String? = q.activeComparer().executeAsOneOrNull()

    /** The faces with a vector of the active comparer, but for the vector. */
    fun faceRows(): List<FaceRow> =
        activeComparer()
            ?.let { comparer ->
                q.faceRows(comparer).executeAsList().map {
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

    /** Every face's neighbour list ([FaceGraph]) by the active comparer, by face ID. */
    fun neighbourLists(): Map<Long, FaceGraph.Near> = activeComparer()?.let(::neighbourLists).orEmpty()

    private fun neighbourLists(comparer: String): Map<Long, FaceGraph.Near> =
        q.nearLists(comparer).executeAsList().associate { it.face_id to FaceGraph.Near.decode(it.near) }

    /** Brings the active comparer's neighbour lists up to date with the faces kept now, faces [restated] with new vectors. */
    private fun updateNeighbours(restated: Collection<Long> = emptyList()) {
        val comparer = activeComparer() ?: return
        val started = System.nanoTime()
        val kept =
            graph?.get()?.takeIf { it.comparer == comparer }
                ?: Graph(comparer, storedVectors(comparer), HashMap(neighbourLists(comparer)))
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
                    kept.vectors[it.face_id] =
                        it.vector to it.scale.toFloat()
                }
            }
            val (changed, gone) = FaceGraph.update(kept.lists, kept.vectors.toVectors())
            graph = SoftReference(kept)
            if (changed.isEmpty() && gone.isEmpty()) return
            derived.transaction {
                gone.chunked(CHUNK).forEach { q.dropNear(comparer, it) }
                changed.forEach { q.putNear(it, comparer, kept.lists.getValue(it).encode()) }
            }
            timing("neighbours ${missing.size} new of ${ids.size} faces ${(System.nanoTime() - started) / 1_000_000}ms")
            facesChanged.value++
        } catch (e: Throwable) {
            graph = null
            throw e
        }
    }

    /** The faces kept at one moment: their rows, neighbour lists and vectors, all for the same faces. */
    class Snapshot(val rows: List<FaceRow>, val lists: Map<Long, FaceGraph.Near>, val vectors: FaceGraph.Vectors)

    /** Every face kept with a vector of the active comparer, with its list and vector, as one consistent [Snapshot]. */
    @Synchronized
    fun faces(): Snapshot =
        activeComparer()?.let { Snapshot(faceRows(), neighbourLists(it), vectors(it)) }
            ?: Snapshot(emptyList(), emptyMap(), FaceGraph.Vectors(LongArray(0), emptyList(), FloatArray(0)))

    /** The neighbour updates' copy of the vectors, or the stored ones when memory dropped it; never a write. */
    private fun vectors(comparer: String): FaceGraph.Vectors =
        (graph?.get()?.takeIf { it.comparer == comparer }?.vectors ?: storedVectors(comparer)).toVectors()

    private fun storedVectors(comparer: String): HashMap<Long, Pair<ByteArray, Float>> =
        q
            .faceVectors(
                comparer,
            ).executeAsList()
            .associateTo(HashMap()) { it.face_id to (it.vector to it.scale.toFloat()) }

    private fun Map<Long, Pair<ByteArray, Float>>.toVectors(): FaceGraph.Vectors {
        val ids = keys.sorted()
        val bytes = ids.map { getValue(it).first }
        return FaceGraph.Vectors(ids.toLongArray(), bytes, FloatArray(ids.size) { getValue(ids[it]).second })
    }

    fun grouping(): FaceGroups.Grouping =
        FaceGroups.Grouping(
            q.groups().executeAsList().associate { it.face_id to it.group_id },
            q.nextGroup().executeAsOneOrNull() ?: 1,
        )

    /** Keeps [grouping] in place of the last, writing only what changed. */
    fun keep(grouping: FaceGroups.Grouping) {
        val before = grouping()
        if (before == grouping) return
        derived.transaction {
            before.placed.keys.forEach { if (it !in grouping.placed) q.dropGroup(it) }
            grouping.placed.forEach { (face, group) ->
                if (before.placed[face] != group) q.putGroup(face, group)
            }
            if (before.nextId != grouping.nextId) q.setNextGroup(grouping.nextId)
        }
    }

    /** The faces kept for [contentKey] with a vector of the active comparer, top to bottom. */
    fun faces(contentKey: String): List<Face> =
        activeComparer()
            ?.let { comparer ->
                q.facesOf(comparer, contentKey).executeAsList().map {
                    Face(
                        it.x0.toInt(),
                        it.y0.toInt(),
                        it.x1.toInt(),
                        it.y1.toInt(),
                        it.keypoints.split(',').map(String::toInt),
                        Int8Vector.decode(it.vector, it.scale.toFloat()),
                        quality(it.size, it.score, it.sharpness, it.yaw, it.pitch, it.norm),
                    )
                }
            }.orEmpty()

    /** The vector kept for [contentKey], or null. */
    fun imageVector(contentKey: String): FloatArray? =
        q.imageVectorOf(contentKey).executeAsOneOrNull()?.let { Int8Vector.decode(it.vector, it.scale.toFloat()) }

    /**
     * Forgets everything found for [kind], which stops being a target, and every analysis
     * attempt a crash left (of any kind; they are per photo): its component was removed. For
     * faces that is every pass, face, vector, list and group.
     */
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
                    graph = null
                    facesChanged.value++
                }

                AnalysisKind.Image -> {
                    q.forgetImageVectors()
                }
            }
        }
        catalog.analysisQueries.forgetAnalysisPasses(passes)
    }

    @Synchronized
    fun forget(contentKeys: Collection<String>) {
        for (chunk in contentKeys.chunked(CHUNK)) {
            derived.transaction {
                q.forgetContentAnalysis(chunk)
                q.forgetContentFaceVectors(chunk)
                q.forgetContentNear(chunk)
                q.forgetContentFaces(chunk)
                q.forgetContentImageVector(chunk)
            }
            catalog.analysisQueries.forgetAnalysisContent(chunk)
        }
        updateNeighbours()
    }

    /**
     * Refills the catalog's mirror from `derived.db` when the two hold a different number
     * of rows: after a catalog rebuild (an empty mirror) or a process that died between the
     * two writes of a new photo. A re-derived photo whose mirror row stayed old is only
     * analysed again. Call when the engine opens.
     */
    @Synchronized
    fun mirror() {
        val comparer = activeComparer()
        if (comparer != null && !q.nearInStep(comparer).executeAsOne()) updateNeighbours()
        val held = q.analysisCount().executeAsOne()
        if (catalog.analysisQueries.analysisStateCount().executeAsOne() == held) return
        val rows = q.analyses().executeAsList()
        catalog.transaction {
            catalog.analysisQueries.clearAnalysisState()
            rows.forEach {
                catalog.analysisQueries.putAnalysisState(it.content_key, it.pass, it.derivation, it.best, it.found)
            }
        }
    }

    /** Each old face is used once, the best overlaps first. */
    private fun foundAgain(found: List<Face>, before: List<BoxesOf>): Map<Int, Long> {
        val old = before.map { floatArrayOf(it.x0.toFloat(), it.y0.toFloat(), it.x1.toFloat(), it.y1.toFloat()) }
        val pairs =
            found.indices.flatMap { i ->
                val f = found[i]
                val box = floatArrayOf(f.x0.toFloat(), f.y0.toFloat(), f.x1.toFloat(), f.y1.toFloat())
                before.indices.map { b -> Triple(i, before[b].id, Faces.iou(box, old[b])) }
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

    private fun quality(size: Long, score: Double, sharpness: Double, yaw: Double, pitch: Double, norm: Double) =
        FaceQuality(size.toInt(), score.toFloat(), sharpness.toFloat(), yaw.toFloat(), pitch.toFloat(), norm.toFloat())

    private companion object {
        const val DONE = "done"
        const val KEPT = "kept"
        const val FAILED = "failed"

        /** Keys per `IN` list, well under SQLite's variable limit. */
        const val CHUNK = 500
    }
}

/** One signed byte per value and one scale: a quarter of the space of floats, moving cosines by well under 0.01. */
object Int8Vector {
    /** [vector] as bytes and its scale; an all-zero vector has scale 0. */
    fun encode(vector: FloatArray): Pair<ByteArray, Float> {
        val largest = vector.maxOfOrNull { abs(it) } ?: 0f
        if (largest == 0f) return ByteArray(vector.size) to 0f
        val scale = largest / MAX
        return ByteArray(vector.size) { (vector[it] / scale).roundToInt().coerceIn(-MAX, MAX).toByte() } to scale
    }

    /** The vector [encode] gave [bytes] and [scale] for, to within one step of the scale. */
    fun decode(bytes: ByteArray, scale: Float): FloatArray = FloatArray(bytes.size) { bytes[it] * scale }

    private const val MAX = 127
}
