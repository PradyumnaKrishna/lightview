// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * One pass of analysis on one photo, given its open models and a way to have the photo at a
 * size ([photo]: its longer side at most the size asked for; null when it can't be decoded).
 * Deterministic: the same pixels and models give the same result. It writes nothing; the
 * [Analysis] stage keeps what it gives.
 */
internal object PassRunner {
    /** What one pass on one photo gave. */
    sealed interface Result {
        /** Something to keep, a failure of the photo's own included. */
        data class Kept(val result: DerivedStore.Result) : Result

        /** The model won't run ([detail]): no photo can be analysed with it. */
        data class Unloadable(val detail: String) : Result
    }

    /** Faces: found on the detector's input, then aligned, embedded and rated from the whole photo. */
    fun faces(pack: ModelPack, detector: FaceDetector, embedder: FaceEmbedder, photo: (Int) -> Pixels?): Result {
        val failed = failed(AnalysisKind.Faces)
        val image = photo(pack.model(Role.FaceDetector).contract.width) ?: return failed(UNDECODABLE)
        val found = detector.detect(image).orElse { return failure(it, failed) }
        if (found.isEmpty()) return Result.Kept(DerivedStore.Result.Faces(emptyList()))
        // Chips are cut from the whole master, not the detector's smaller input, so small
        // faces in group photos keep their detail.
        val whole = photo(WHOLE) ?: return failed(UNDECODABLE)
        val side = pack.model(Role.FaceEmbedder).contract.width
        val template = Faces.arcface(side)
        val points = found.map { Align.pointsIn(whole, it) }
        val chips = points.map { Align.chip(whole, it, template, side) }
        val raw = embedder.embed(chips).orElse { return failure(it, failed) }
        if (raw.size != found.size) return failed("${raw.size} vectors for ${found.size} faces")
        val faces =
            found.indices.map { i ->
                val norm = sqrt(raw[i].fold(0.0) { s, x -> s + x * x }).toFloat()
                if (!(norm > 0f) || !norm.isFinite()) return failed(NOT_FINITE)
                val f = found[i]
                val size = maxOf((f.right - f.left) * whole.width, (f.bottom - f.top) * whole.height).roundToInt()
                val quality = FaceQuality.of(points[i], template, size, f.score, chips[i], norm)
                stored(f, FloatArray(raw[i].size) { raw[i][it] / norm }, quality) ?: return failed(NOT_FINITE)
            }
        return Result.Kept(DerivedStore.Result.Faces(faces))
    }

    /** One vector for the whole photo. */
    fun image(pack: ModelPack, encoder: ImageEncoder, photo: (Int) -> Pixels?): Result {
        val failed = failed(AnalysisKind.Image)
        val image = photo(pack.model(Role.ImageEncoder).contract.width) ?: return failed(UNDECODABLE)
        val vector = encoder.encode(image).orElse { return failure(it, failed) }
        return if (vector.all(Float::isFinite)) Result.Kept(DerivedStore.Result.Image(vector)) else failed(NOT_FINITE)
    }

    private fun failed(kind: AnalysisKind) = { detail: String -> Result.Kept(DerivedStore.Result.Failed(kind, detail)) }

    private fun failure(f: Inferred.Failure, failed: (String) -> Result): Result =
        when (f) {
            is Inferred.InputRejected -> failed(f.detail)
            is Inferred.ModelBroken -> Result.Unloadable(f.detail)
        }

    /** Null when a value isn't a number. */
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

    /** A long side larger than any master: decoded whole. */
    private const val WHOLE = 1 shl 14

    private const val UNDECODABLE = "the preview couldn't be decoded"
    private const val NOT_FINITE = "the model gave values that aren't numbers"
}
