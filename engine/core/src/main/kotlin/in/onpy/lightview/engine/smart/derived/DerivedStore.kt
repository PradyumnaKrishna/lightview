// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.derived

import `in`.onpy.lightview.engine.catalog.db.Analysis_target
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.common.Logger
import `in`.onpy.lightview.engine.data.identity.FaceBox
import `in`.onpy.lightview.engine.derived.db.BoxesOf
import `in`.onpy.lightview.engine.derived.db.DerivedDatabase
import `in`.onpy.lightview.engine.models.AnalysisKind
import `in`.onpy.lightview.engine.models.DetectedFace
import `in`.onpy.lightview.engine.models.ModelKey
import `in`.onpy.lightview.engine.models.map
import `in`.onpy.lightview.engine.smart.analysis.FaceQuality
import `in`.onpy.lightview.engine.smart.analysis.Faces
import `in`.onpy.lightview.engine.smart.analysis.ImageSet
import `in`.onpy.lightview.engine.smart.analysis.Pass
import `in`.onpy.lightview.engine.smart.analysis.PassId
import `in`.onpy.lightview.engine.smart.people.FaceGraph
import `in`.onpy.lightview.engine.smart.people.FaceGroups
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.ref.SoftReference
import java.time.Clock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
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
 * - Image vectors are read from one [ImageSet] at a time; another becomes active only once complete
 *   ([switchImageSet]).
 *
 * Rows are keyed by the kept content key, which outlives catalog rebuilds.
 */
class DerivedStore(
    private val derived: DerivedDatabase,
    private val catalog: CatalogDatabase,
    private val clock: Clock,
    private val log: Logger = Logger.None,
) {
    private val q = derived.derivedQueries

    /** Kept between batches so each reads only its new faces; soft, so a phone short of memory drops them. */
    private val graphs = ConcurrentHashMap<String, SoftReference<Graph>>()

    fun dropCaches() {
        graphs.clear()
        dropImageVectors()
    }

    fun dropImageVectors() {
        synchronized(vectorsLock) { imageVectors = null }
    }

    /** Counts every change to image vectors, for scores worked out from them ([imageWriteCount]). */
    private val imageWrites = AtomicLong()

    /**
     * One set's vectors, as search reads them, kept in step with every write to them: a search
     * scores the whole set, and reading it costs more than scoring it.
     */
    class ImageVectors internal constructor(internal val set: ImageSet) {
        private val keys = ArrayList<String>()
        private val vectors = ArrayList<ByteArray>()
        private var scales = FloatArray(0)
        private val at = HashMap<String, Int>()

        @Synchronized
        internal fun put(key: String, vector: ByteArray, scale: Float) {
            val i = at[key]
            if (i != null) {
                vectors[i] = vector
                scales[i] = scale
                return
            }
            at[key] = keys.size
            if (keys.size == scales.size) scales = scales.copyOf(maxOf(64, scales.size * 2))
            scales[keys.size] = scale
            keys += key
            vectors += vector
        }

        @Synchronized
        internal fun remove(key: String) {
            val i = at.remove(key) ?: return
            val last = keys.lastIndex
            if (i != last) {
                keys[i] = keys[last]
                vectors[i] = vectors[last]
                scales[i] = scales[last]
                at[keys[i]] = i
            }
            keys.removeAt(last)
            vectors.removeAt(last)
        }

        /** Cosines with [query], at [floor] or above, by content key. */
        @Synchronized
        fun scores(query: UnitVector, floor: Float): Map<String, Float> {
            val q = query.values
            val scores = HashMap<String, Float>()
            for (n in keys.indices) {
                val vector = vectors[n]
                var dot = 0f
                for (i in vector.indices) dot += vector[i] * q[i]
                val score = dot * scales[n]
                if (score >= floor) scores[keys[n]] = score
            }
            return scores
        }
    }

    /** Held strongly (about 43 MB for 50,000 photos) while search may use them ([dropImageVectors]). */
    private val vectorsLock = Any()
    private var imageVectors: ImageVectors? = null

    private class Graph(val vectors: HashMap<Long, Pair<ByteArray, Float>>, val lists: HashMap<Long, FaceGraph.Near>)

    private val facesChanged = MutableStateFlow(0L)

    val facesChanges: StateFlow<Long> = facesChanged.asStateFlow()

    sealed interface Result {
        val kind: AnalysisKind

        data class Faces(val faces: List<Face>, val best: Float, val finder: ModelKey, val comparer: ModelKey) :
            Result {
            override val kind = AnalysisKind.Faces
        }

        data class Vectors(val comparer: ModelKey, val points: Map<Long, List<Int>>, val vectors: Map<Long, Embedded>) :
            Result {
            override val kind = AnalysisKind.Faces
        }

        data class Image(val vector: UnitVector, val set: ImageSet) : Result {
            override val kind = AnalysisKind.Image
        }

        /** [set] is the image set a failed image pass leaves without the photo. */
        data class Failed(override val kind: AnalysisKind, val detail: String, val set: ImageSet? = null) : Result
    }

    /**
     * Box and keypoints in thousandths of the upright master, so the same face has the same box on any
     * device and model.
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

    class Embedded(val vector: FloatArray, val norm: Float)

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
        val masters = keys.flatMapTo(HashSet()) { catalog.previewQueries.masterAmong(it, KEPT).executeAsList() }
        val originals = keys.flatMapTo(HashSet()) { catalog.previewQueries.onPhoneAmong(it).executeAsList() }
        val points = pointsOf(all.filter { it.result is Result.Vectors }.map { it.contentKey })
        val records =
            all.filter {
                (it.pass.value to it.derivation) in current &&
                    it.contentKey !in replaced &&
                    (it.contentKey in masters || it.contentKey in originals) &&
                    (it.result !is Result.Vectors || it.result.points == points[it.contentKey].orEmpty())
            }
        if (records.isEmpty()) return 0
        val now = clock.millis()
        val restated = HashMap<String, MutableList<Long>>()
        val restatedContent = mutableListOf<Pair<String, PassId>>()
        val found = found(records, targets)
        val encoded = HashMap<String, Pair<ByteArray, Float>>()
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
                        val (encoder, version) = result.set
                        q.startImageSet(encoder.value, version)
                        val (bytes, scale) = Int8Vector.encode(result.vector.values).also { encoded[key] = it }
                        q.putImageVector(key, encoder.value, version, bytes, scale.toDouble())
                    }

                    is Result.Failed -> {
                        result.set?.let { q.dropImageVector(key, it.encoder.value, it.version) }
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
        if (records.any { it.result.kind == AnalysisKind.Image }) {
            synchronized(vectorsLock) {
                imageVectors?.let { kept ->
                    for ((key, _, _, result) in records) {
                        when {
                            result is Result.Image && result.set == kept.set -> {
                                val (bytes, scale) = encoded.getValue(key)
                                kept.put(key, bytes, scale)
                            }

                            result is Result.Failed && result.set == kept.set -> {
                                kept.remove(key)
                            }
                        }
                    }
                }
            }
            imageWrites.incrementAndGet()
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
     * A gated find that failed keeps what it held before: its failure changed no faces, and compare must
     * still be due on them.
     */
    private fun found(records: List<Record>, targets: List<Analysis_target>): Map<Record, Long?> {
        val gated = targets.filter { it.gate != null }.map { it.pass }.toSet()
        val before =
            records
                .filter { it.result is Result.Failed && it.pass.value in gated }
                .map { it.contentKey }
                .distinct()
                .chunked(CHUNK)
                .flatMap { q.foundAmong(it).executeAsList() }
                .associate { (it.content_key to it.pass) to it.found }
        return records.associateWith { record ->
            val result = record.result
            when {
                result is Result.Faces -> result.faces.size.toLong()
                result is Result.Failed && record.pass.value in gated -> before[record.contentKey to record.pass.value]
                else -> null
            }
        }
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
        val gone = before.map { it.id }.filterNot { it in kept }
        if (gone.isEmpty()) return
        q.comparersOfFaces(gone).executeAsList().forEach { c -> restated.getOrPut(c) { mutableListOf() } }
        gone.forEach(::removeFace)
    }

    private fun removeFace(id: Long) {
        q.dropFace(id)
        q.dropFaceVectors(id)
        q.dropFaceNear(id)
    }

    /** [FaceQuality.norm] is null until the active comparer embeds it. */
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
        facesChanged.value++
    }

    private fun complete(comparer: ModelKey): Boolean {
        val analysis = catalog.analysisQueries
        if (!analysis.anyTargetWith(comparer.value).executeAsOne()) return false
        val everyFind = !analysis.anyFindTargetWithout(comparer.value, PassId.Compare.value).executeAsOne()
        if (everyFind && facesLacking(comparer) == 0) return true
        if (analysis.openOfKindWith(comparer.value).executeAsList().isNotEmpty()) return false
        val lacking = q.contentLacking(comparer.value).executeAsList()
        val finished =
            lacking.chunked(CHUNK).flatMapTo(HashSet()) { analysis.finishedWith(comparer.value, it).executeAsList() }
        return lacking.all(finished::contains)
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
        derived.transaction {
            q.dropComparerVectors(comparer.value)
            q.dropComparerNear(comparer.value)
            q.forgetPassWith(PassId.Compare.value, comparer.value)
        }
        catalog.analysisQueries.forgetAnalysisPassWith(PassId.Compare.value, comparer.value)
        graphs.remove(comparer.value)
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

    class Snapshot(
        val comparer: ModelKey?,
        val rows: List<FaceRow>,
        val lists: Map<Long, FaceGraph.Near>,
        val vectors: FaceGraph.Vectors,
    )

    @Synchronized
    fun faces(): Snapshot {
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
            faceRows(),
            // A copy: the next update changes the cached map in place.
            graph?.lists?.let(::HashMap) ?: neighbourLists(comparer.value),
            (graph?.vectors ?: storedVectors(comparer.value)).toVectors(),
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

    /** Keypoints in thousandths, x then y per point. */
    fun points(contentKey: String): Map<Long, List<Int>> =
        q.pointsOf(contentKey).executeAsList().associate { it.id to it.keypoints.split(',').map(String::toInt) }

    private fun pointsOf(contentKeys: List<String>): Map<String, Map<Long, List<Int>>> =
        contentKeys
            .distinct()
            .chunked(CHUNK)
            .flatMap { q.pointsAmong(it).executeAsList() }
            .groupBy({ it.content_key }, { it.id to it.keypoints.split(',').map(String::toInt) })
            .mapValues { it.value.toMap() }

    /** Counts every change to image vectors: scores worked out before a change may be out of date. */
    fun imageWriteCount(): Long = imageWrites.get()

    /** [set]'s vectors, read from the database only when they aren't kept. */
    fun imageVectors(set: ImageSet): ImageVectors =
        synchronized(vectorsLock) {
            // Read under the lock that writes take to apply themselves, so none is missed or applied twice.
            imageVectors?.takeIf { it.set == set } ?: ImageVectors(set).also { kept ->
                q.imageVectorsOfSet(set.encoder.value, set.version).executeAsList().forEach {
                    kept.put(it.content_key, it.vector, it.scale.toFloat())
                }
                imageVectors = kept
            }
        }

    /** The set search reads; null until any photo was encoded. */
    fun activeImageSet(): ImageSet? =
        q.activeImageSet().executeAsOneOrNull()?.let {
            ImageSet(ModelKey(it.encoder), it.version)
        }

    /**
     * Makes [pass]'s set active once it is complete, as [switchComparer] does for faces, and drops sets
     * neither active nor [pass]'s. Complete: [pass] is the image target, no photo is open for it, and
     * every photo with another set's vector has [pass]'s or is finished for it, so an empty catalog
     * being rebuilt isn't taken for a finished one.
     */
    @Synchronized
    fun switchImageSet(pass: Pass.Encode) {
        val target = pass.set
        val active = activeImageSet() ?: return
        if (active != target && completeImageSet(pass)) {
            q.switchImageSet(target.encoder.value, target.version)
            synchronized(vectorsLock) { imageVectors = null }
        }
        val kept = setOf(activeImageSet(), target)
        q
            .imageSets()
            .executeAsList()
            .map { ImageSet(ModelKey(it.encoder), it.version) }
            .filter { it !in kept }
            .forEach { q.dropImageSet(it.encoder.value, it.version) }
    }

    private fun completeImageSet(pass: Pass.Encode): Boolean {
        val analysis = catalog.analysisQueries
        val (encoder, version) = pass.set
        val current =
            analysis.analysisTargets().executeAsList().any {
                it.pass == pass.id.value &&
                    it.derivation == pass.derivation
            }
        if (!current || analysis.openOfKindWith(encoder.value).executeAsList().isNotEmpty()) return false
        val lacking = q.imageContentLacking(encoder.value, version).executeAsList()
        val finished =
            lacking.chunked(CHUNK).flatMapTo(HashSet()) { analysis.finishedWith(encoder.value, it).executeAsList() }
        return lacking.all(finished::contains)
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
                    graphs.clear()
                    facesChanged.value++
                }

                AnalysisKind.Image -> {
                    q.forgetImageVectors()
                    q.forgetImageState()
                }
            }
        }
        if (kind == AnalysisKind.Image) {
            synchronized(vectorsLock) { imageVectors = null }
            imageWrites.incrementAndGet()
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
        synchronized(vectorsLock) { imageVectors?.let { kept -> contentKeys.forEach(kept::remove) } }
        imageWrites.incrementAndGet()
        updateNeighbours()
    }

    /**
     * Call when the engine opens: refills the mirror after a catalog rebuild, or a process that died
     * between the two writes.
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
    fun encode(vector: FloatArray): Pair<ByteArray, Float> {
        val largest = vector.maxOfOrNull { abs(it) } ?: 0f
        if (largest == 0f) return ByteArray(vector.size) to 0f
        val scale = largest / MAX
        return ByteArray(vector.size) { (vector[it] / scale).roundToInt().coerceIn(-MAX, MAX).toByte() } to scale
    }

    fun decode(bytes: ByteArray, scale: Float): FloatArray = FloatArray(bytes.size) { bytes[it] * scale }

    private const val MAX = 127
}
