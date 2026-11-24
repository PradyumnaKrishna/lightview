// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.derived.db.DerivedDatabase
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
 * Rows are keyed by the kept content key, which outlives catalog rebuilds.
 */
class DerivedStore(
    private val derived: DerivedDatabase,
    private val catalog: CatalogDatabase,
    private val clock: Clock,
) {
    private val q = derived.derivedQueries

    /** What analysing one photo for one kind gave. */
    sealed interface Result {
        val kind: AnalysisKind

        /** Faces found, maybe none. */
        data class Faces(val faces: List<Face>) : Result {
            override val kind = AnalysisKind.Faces
        }

        /** The photo's vector. */
        data class Image(val vector: FloatArray) : Result {
            override val kind = AnalysisKind.Image
        }

        /** The photo could not be analysed under this derivation ([detail], for the log); it is not tried again until that changes. */
        data class Failed(override val kind: AnalysisKind, val detail: String) : Result
    }

    /**
     * A face in a photo: its box and keypoints in thousandths of the upright master's width
     * and height (0–1000), so the same face has the same box on any device and under any
     * model; the detector's [score] and the matcher's [vector].
     */
    data class Face(
        val x0: Int,
        val y0: Int,
        val x1: Int,
        val y1: Int,
        val keypoints: List<Int>,
        val score: Float,
        val vector: FloatArray,
    ) {
        companion object {
            /** The scale of a face's box and keypoints: thousandths of the photo's width and height. */
            const val THOUSANDTHS = 1000
        }

        init {
            require(keypoints.size == DetectedFace.KEYPOINTS * 2) { "Five keypoints, x then y" }
            require(listOf(x0, y0, x1, y1).all { it in 0..THOUSANDTHS } && x0 <= x1 && y0 <= y1) { "Bad box" }
        }
    }

    /** For whoever writes the Analysis stage's targets or removes a component, so neither interleaves with [record]. */
    fun <T> locked(block: () -> T): T = synchronized(this) { block() }

    /** One photo's result for one kind, under [derivation]. */
    data class Record(val contentKey: String, val derivation: String, val result: Result)

    /**
     * Keeps [records] (one transaction in `derived.db`), each replacing what its photo had
     * for its kind, then mirrors them in the catalog; those no longer wanted (see the class)
     * are left out.
     */
    @Synchronized
    fun record(all: List<Record>) {
        val targets =
            catalog.analysisQueries
                .analysisTargets()
                .executeAsList()
                .map { it.kind to it.derivation }
                .toSet()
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
                (it.result.kind.dbValue to it.derivation) in targets &&
                    it.contentKey !in replaced &&
                    catalog.previewQueries
                        .stateOf(it.contentKey)
                        .executeAsOneOrNull()
                        ?.master == KEPT
            }
        if (records.isEmpty()) return
        val now = clock.millis()
        derived.transaction {
            for ((key, derivation, result) in records) {
                when (result) {
                    is Result.Faces -> {
                        q.dropFaces(key)
                        for (f in result.faces) {
                            val (bytes, scale) = Int8Vector.encode(f.vector)
                            q.putFace(
                                key,
                                f.x0.toLong(),
                                f.y0.toLong(),
                                f.x1.toLong(),
                                f.y1.toLong(),
                                f.keypoints.joinToString(","),
                                f.score.toDouble(),
                                bytes,
                                scale.toDouble(),
                            )
                        }
                    }

                    is Result.Image -> {
                        val (bytes, scale) = Int8Vector.encode(result.vector)
                        q.putImageVector(key, bytes, scale.toDouble())
                    }

                    is Result.Failed -> {
                        when (result.kind) {
                            AnalysisKind.Faces -> q.dropFaces(key)
                            AnalysisKind.Image -> q.dropImageVector(key)
                        }
                    }
                }
                val outcome = if (result is Result.Failed) FAILED else DONE
                q.putAnalysis(key, result.kind.dbValue, derivation, outcome, now)
            }
        }
        catalog.transaction {
            records.forEach {
                catalog.analysisQueries.putAnalysisState(
                    it.contentKey,
                    it.result.kind.dbValue,
                    it.derivation,
                )
            }
        }
    }

    /** The faces kept for [contentKey], top to bottom. */
    fun faces(contentKey: String): List<Face> =
        q.facesOf(contentKey).executeAsList().map {
            Face(
                it.x0.toInt(),
                it.y0.toInt(),
                it.x1.toInt(),
                it.y1.toInt(),
                it.keypoints.split(',').map(String::toInt),
                it.score.toFloat(),
                Int8Vector.decode(it.vector, it.scale.toFloat()),
            )
        }

    /** The vector kept for [contentKey], or null. */
    fun imageVector(contentKey: String): FloatArray? =
        q.imageVectorOf(contentKey).executeAsOneOrNull()?.let { Int8Vector.decode(it.vector, it.scale.toFloat()) }

    /**
     * Forgets everything found for [kind], which stops being a target, and every analysis
     * attempt a crash left (of any kind; they are per photo): its component was removed.
     */
    @Synchronized
    fun forget(kind: AnalysisKind) {
        catalog.transaction {
            catalog.analysisQueries.dropAnalysisTarget(kind.dbValue)
            catalog.analysisQueries.dropAnalysisAttempts()
        }
        derived.transaction {
            q.forgetKind(kind.dbValue)
            when (kind) {
                AnalysisKind.Faces -> q.forgetFaces()
                AnalysisKind.Image -> q.forgetImageVectors()
            }
        }
        catalog.analysisQueries.forgetAnalysisKind(kind.dbValue)
    }

    @Synchronized
    fun forget(contentKeys: Collection<String>) {
        for (chunk in contentKeys.chunked(CHUNK)) {
            derived.transaction {
                q.forgetContentAnalysis(chunk)
                q.forgetContentFaces(chunk)
                q.forgetContentImageVector(chunk)
            }
            catalog.analysisQueries.forgetAnalysisContent(chunk)
        }
    }

    /**
     * Refills the catalog's mirror from `derived.db` when the two hold a different number
     * of rows: after a catalog rebuild (an empty mirror) or a process that died between the
     * two writes of a new photo. A re-derived photo whose mirror row stayed old is only
     * analysed again. Call when the engine opens.
     */
    fun mirror() {
        val held = q.analysisCount().executeAsOne()
        if (catalog.analysisQueries.analysisStateCount().executeAsOne() == held) return
        val rows = q.analyses().executeAsList()
        catalog.transaction {
            catalog.analysisQueries.clearAnalysisState()
            rows.forEach { catalog.analysisQueries.putAnalysisState(it.content_key, it.kind, it.derivation) }
        }
    }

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
