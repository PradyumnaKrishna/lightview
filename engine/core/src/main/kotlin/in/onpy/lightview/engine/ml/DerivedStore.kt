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
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Owns these invariants:
 * - The catalog's mirror (`analysis_state`) never claims more than `derived.db` holds: results are
 *   written there first, so a process dying in between leaves those photos due again.
 * - Nothing forgotten comes back: [record] and [forget] share one lock, and [record] drops results for a
 *   removed component, a deleted photo or a preview being replaced.
 * - A photo's faces are one find pass's whole set ([deeperOwns]). Faces found again keep their IDs; a
 *   compare pass's vectors are kept only while the faces it was given stand.
 * - Every face's neighbour lists match the faces kept, per comparer ([FaceGraph]).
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

    /** Kept between batches so each reads only its new faces; soft, so a phone short of memory drops them. */
    private val graphs = ConcurrentHashMap<String, SoftReference<Graph>>()

    /** Drops the cache of vectors and lists: the next update reads them again. For a phone short of memory. */
    fun dropCaches() {
        graphs.clear()
    }

    private class Graph(val vectors: HashMap<Long, Pair<ByteArray, Float>>, val lists: HashMap<Long, FaceGraph.Near>)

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

        data class Vectors(val comparer: ModelKey, val points: Map<Long, List<Int>>, val vectors: Map<Long, Embedded>) :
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

    /** A face's unit [vector] by one comparer, and its length before ([FaceQuality.norm]). */
    class Embedded(val vector: FloatArray, val norm: Float)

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
                    (it.result !is Result.Vectors || it.result.points == points(it.contentKey)) &&
                    catalog.previewQueries
                        .stateOf(it.contentKey)
                        .executeAsOneOrNull()
                        ?.master == KEPT
            }
        if (records.isEmpty()) return 0
        val now = clock.millis()
        val restated = HashMap<String, MutableList<Long>>()
        val restatedContent = mutableListOf<Pair<String, PassId>>()
        val found = records.associateWith { found(it, targets) }
        derived.transaction {
            for (record in records) {
                val (key, pass, derivation, result) = record
                when (result) {
                    is Result.Faces -> {
                        if (!deeperOwns(key, pass, result, targets)) {
                            q.startGrouping(result.comparer.value)
                            writeFaces(key, result, restated)
                            // The passes after this one ran on a face set that is gone.
                            deeperPasses(pass).forEach { q.dropAnalysis(key, it.value) }
                            restatedContent += key to pass
                        }
                    }

                    is Result.Vectors -> {
                        // A face skipped now may hold a provisional vector from before it was found again.
                        for (id in result.points.keys - result.vectors.keys) q.dropFaceVector(id, result.comparer.value)
                        for ((id, embedded) in result.vectors) {
                            val (bytes, scale) = Int8Vector.encode(embedded.vector)
                            q.putFaceVector(
                                id,
                                result.comparer.value,
                                bytes,
                                scale.toDouble(),
                                embedded.norm.toDouble(),
                            )
                        }
                        restated.getOrPut(result.comparer.value) { mutableListOf() } += result.points.keys
                    }

                    is Result.Image -> {
                        val (bytes, scale) = Int8Vector.encode(result.vector)
                        q.putImageVector(key, bytes, scale.toDouble())
                    }

                    is Result.Failed -> {
                        if (result.kind == AnalysisKind.Image) q.dropImageVector(key)
                    }
                }
                q.putAnalysis(
                    key,
                    pass.value,
                    derivation,
                    if (result is Result.Failed) FAILED else DONE,
                    now,
                    (result as? Result.Faces)?.best?.toDouble(),
                    found[record],
                )
            }
            // Their vectors changed: their lists are made again (FaceGraph).
            restated.forEach { (comparer, ids) -> ids.chunked(CHUNK).forEach { q.dropNear(comparer, it) } }
        }
        catalog.transaction {
            records.forEach {
                catalog.analysisQueries.putAnalysisState(
                    it.contentKey,
                    it.pass.value,
                    it.derivation,
                    (it.result as? Result.Faces)?.best?.toDouble(),
                    found[it],
                )
            }
            restatedContent.forEach { (key, pass) ->
                deeperPasses(pass).forEach { catalog.analysisQueries.dropAnalysisState(key, it.value) }
            }
        }
        updateNeighbours(restated)
        return records.size
    }

    /**
     * How many faces [record]'s pass leaves the photo with, for `analysis_due`: a find's own, and
     * for a gated find that failed, what it held before, as its failure changed no faces and
     * compare must still be due on them. Null for any other pass or failure.
     */
    private fun found(record: Record, targets: List<Analysis_target>): Long? {
        val result = record.result
        if (result is Result.Faces) return result.faces.size.toLong()
        val gated = targets.any { it.pass == record.pass.value && it.gate != null }
        if (result !is Result.Failed || !gated) return null
        return q.foundOf(record.contentKey, record.pass.value).executeAsOneOrNull()?.found
    }

    private fun deeperPasses(pass: PassId) = PassId.entries.filter { it.kind == AnalysisKind.Faces && it > pass }

    /**
     * A find pass writes a photo's whole face set, so a shallower finder's would undo a deeper finder's
     * faces. The deeper pass holds them only once it succeeded on the photo.
     */
    private fun deeperOwns(key: String, pass: PassId, result: Result.Faces, targets: List<Analysis_target>): Boolean {
        val deeper = targets.firstOrNull { it.after == pass.value && it.gate != null } ?: return false
        val sent = result.faces.isNotEmpty() || deeper.gate?.let { result.best >= it } == true
        return sent && q.hasDoneAnalysis(key, deeper.pass).executeAsOne()
    }

    /**
     * A face found again (boxes overlapping enough) keeps its ID, so its group outlives a new model or
     * pre-processing.
     */
    private fun writeFaces(key: String, found: Result.Faces, restated: HashMap<String, MutableList<Long>>) {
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
            val (bytes, scale) = Int8Vector.encode(f.vector)
            q.putFaceVector(
                id ?: q.lastFaceId().executeAsOne(),
                found.comparer.value,
                bytes,
                scale.toDouble(),
                checkNotNull(quality.norm).toDouble(),
            )
        }
        val kept = again.values.toSet()
        restated.getOrPut(found.comparer.value) { mutableListOf() } += kept
        before.forEach {
            if (it.id !in kept) {
                q.comparersOf(it.id).executeAsList().forEach { c -> restated.getOrPut(c) { mutableListOf() } }
                removeFace(it.id)
            }
        }
    }

    private fun removeFace(id: Long) {
        q.dropFace(id)
        q.dropFaceVectors(id)
        q.dropFaceNear(id)
    }

    /**
     * A face kept, without its vector: its ID, photo, box in thousandths and quality, whose
     * [FaceQuality.norm] is null when it has no vector of the active comparer yet.
     */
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
    fun activeComparer(): ModelKey? = q.activeComparer().executeAsOneOrNull()?.let(::ModelKey)

    /** How many faces kept have no vector of [comparer]. */
    fun facesLacking(comparer: ModelKey): Int = q.facesLacking(comparer.value).executeAsOne().toInt()

    fun faceCount(): Int = q.faceCount().executeAsOne().toInt()

    /** What [switchComparer] did. */
    sealed interface Switch {
        /**
         * Nothing changed. [left] faces are on photos a target pass of faces has open, as the
         * comparer embeds them all again, or lack its vector anywhere when no target pass runs it.
         */
        data class NotComplete(val left: Int) : Switch

        data object Done : Switch
    }

    /**
     * Makes [comparer] the active one, all or nothing: only once a target pass runs it, no
     * target pass of its kind has a photo open (`analysis_open`), so a find still to run can't
     * leave it faces to embed, and every face lacking its vector is on a photo the catalog has
     * finished for it or set aside, so an empty catalog being rebuilt isn't taken for a finished
     * one. A comparer every face has, which every target find pass embeds with (the first
     * pass's), is complete whatever is open, so going back to it is at once. Its lists are kept
     * up to date already, so nothing is rebuilt; [facesChanges] counts up so People groups
     * again. The comparer left behind stays until [dropComparersBut]. With no face kept yet, or
     * [comparer] active already, it is [Switch.Done] with no change.
     *
     * With [fallback], an active [comparer] missing most faces' vectors gives way to [fallback]
     * when that has more, until [comparer] is complete: earlier builds switched during a
     * catalog rebuild to a comparer that had embedded nothing, and People showed no groups.
     */
    @Synchronized
    fun switchComparer(comparer: ModelKey, fallback: ModelKey? = null): Switch {
        val active = activeComparer() ?: return Switch.Done
        if (active == comparer) {
            if (fallback == null || fallback == comparer) return Switch.Done
            val lacking = facesLacking(comparer)
            if (lacking * 2 <= faceCount() || facesLacking(fallback) >= lacking) return Switch.Done
            make(fallback)
            return Switch.NotComplete(left(comparer) ?: 0)
        }
        left(comparer)?.let { return Switch.NotComplete(it) }
        make(comparer)
        return Switch.Done
    }

    private fun make(comparer: ModelKey) {
        q.switchComparer(comparer.value)
        facesChanged.value++
    }

    /**
     * The faces [comparer] has still to reach before it may be active ([switchComparer]), which may
     * be 0 while photos are open; null once it is complete.
     */
    private fun left(comparer: ModelKey): Int? {
        val analysis = catalog.analysisQueries
        if (!analysis.anyTargetWith(comparer.value).executeAsOne()) return facesLacking(comparer)
        val everyFind = !analysis.anyFindTargetWithout(comparer.value, PassId.Compare.value).executeAsOne()
        if (everyFind && facesLacking(comparer) == 0) return null
        val open = analysis.openOfKindWith(comparer.value).executeAsList()
        if (open.isNotEmpty()) return open.chunked(CHUNK).sumOf { q.facesIn(it).executeAsOne() }.toInt()
        val lacking = q.contentLacking(comparer.value).executeAsList()
        val finished =
            lacking.chunked(CHUNK).flatMapTo(HashSet()) { analysis.finishedWith(comparer.value, it).executeAsList() }
        val unfinished = lacking.filterNot(finished::contains)
        if (unfinished.isEmpty()) return null
        return unfinished.chunked(CHUNK).sumOf { q.facesIn(it).executeAsOne() }.toInt()
    }

    /**
     * Drops every comparer kept but the active one and [kept] ([dropComparer]): for whoever
     * records the Analysis stage's targets, holding [locked].
     */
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
        derived.transaction {
            q.dropComparerVectors(comparer.value)
            q.dropComparerNear(comparer.value)
            q.forgetPassWith(PassId.Compare.value, comparer.value)
        }
        catalog.analysisQueries.forgetAnalysisPassWith(PassId.Compare.value, comparer.value)
        graphs.remove(comparer.value)
    }

    /** Every face kept, but for its vector. */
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

    private fun neighbourLists(comparer: String): Map<Long, FaceGraph.Near> =
        q.nearLists(comparer).executeAsList().associate { it.face_id to FaceGraph.Near.decode(it.near) }

    private fun updateNeighbours(
        restated: Map<String, Collection<Long>> =
            (q.comparers().executeAsList() + graphs.keys).associateWith {
                emptyList()
            },
    ) {
        var changed = false
        for ((comparer, ids) in restated) {
            if (updateNeighbours(comparer, ids)) changed = true
        }
        if (changed) facesChanged.value++
    }

    /** Brings [comparer]'s lists up to date; whether any changed. */
    private fun updateNeighbours(comparer: String, restated: Collection<Long>): Boolean {
        val started = System.nanoTime()
        val kept = graphs[comparer]?.get() ?: Graph(storedVectors(comparer), HashMap(neighbourLists(comparer)))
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
            graphs[comparer] = SoftReference(kept)
            if (changed.isEmpty() && gone.isEmpty()) return false
            derived.transaction {
                gone.chunked(CHUNK).forEach { q.dropNear(comparer, it) }
                changed.forEach { q.putNear(it, comparer, kept.lists.getValue(it).encode()) }
            }
            timing(
                "neighbours $comparer ${missing.size} new of ${ids.size} faces " +
                    "${(System.nanoTime() - started) / 1_000_000}ms",
            )
            return true
        } catch (e: Throwable) {
            graphs.remove(comparer)
            throw e
        }
    }

    /**
     * The faces kept at one moment: every face's row, and the [comparer]'s lists and vectors of
     * those that have its vector.
     */
    class Snapshot(
        val comparer: ModelKey?,
        val rows: List<FaceRow>,
        val lists: Map<Long, FaceGraph.Near>,
        val vectors: FaceGraph.Vectors,
    )

    /**
     * Every face kept, with the active comparer's lists and vectors, as one consistent [Snapshot];
     * [laps] times reading each. The lists and vectors are the neighbour updates' copy, which
     * matches what is stored once each write returns, or the stored ones when memory dropped it.
     */
    @Synchronized
    fun faces(laps: Laps = Laps()): Snapshot {
        val comparer =
            activeComparer()
                ?: return Snapshot(
                    null,
                    emptyList(),
                    emptyMap(),
                    FaceGraph.Vectors(LongArray(0), emptyList(), FloatArray(0)),
                )
        val graph = graphs[comparer.value]?.get()
        return Snapshot(
            comparer,
            laps.lap("rows") { faceRows() },
            // A copy: the next update changes the cached map in place.
            laps.lap("lists") { graph?.lists?.let(::HashMap) ?: neighbourLists(comparer.value) },
            laps.lap("vectors") { (graph?.vectors ?: storedVectors(comparer.value)).toVectors() },
        )
    }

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

    /** Keeps [grouping] in place of [before], the last [grouping] read, writing only what changed. */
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

    /** The faces kept for [contentKey] with a vector of the active comparer, top to bottom. */
    fun faces(contentKey: String): List<Face> =
        activeComparer()
            ?.let { comparer ->
                q.facesOf(comparer.value, contentKey).executeAsList().map {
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

    /** The faces kept for [contentKey] by ID, each with its keypoints in thousandths, x then y per point. */
    fun points(contentKey: String): Map<Long, List<Int>> =
        q.pointsOf(contentKey).executeAsList().associate { it.id to it.keypoints.split(',').map(String::toInt) }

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
                    graphs.clear()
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
        if (q.comparers().executeAsList().any { !q.nearInStep(it).executeAsOne() }) updateNeighbours()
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

    private fun quality(size: Long, score: Double, sharpness: Double, yaw: Double, pitch: Double, norm: Double?) =
        FaceQuality(size.toInt(), score.toFloat(), sharpness.toFloat(), yaw.toFloat(), pitch.toFloat(), norm?.toFloat())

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
