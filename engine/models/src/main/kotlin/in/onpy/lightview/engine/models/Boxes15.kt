// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.models

import `in`.onpy.lightview.engine.common.EngineInternal
import kotlin.math.max
import kotlin.math.min

/**
 * Maps coordinates in a letterboxed model input back to the original image: `inputX = x * scale + padX`
 * and `inputY = y * scale + padY`. [width] and [height] are the original image's pixel dimensions.
 */
data class Letterbox(
    val width: Int,
    val height: Int,
    val scale: Float = 1f,
    val padX: Float = 0f,
    val padY: Float = 0f,
) {
    init {
        require(width > 0 && height > 0) { "Empty image: ${width}x$height" }
        require(scale.isFinite() && scale > 0f) { "Invalid scale: $scale" }
        require(padX.isFinite() && padY.isFinite()) { "Invalid pad: $padX, $padY" }
    }

    fun x(input: Float): Float = (input - padX) / scale

    fun y(input: Float): Float = (input - padY) / scale
}

/**
 * Decodes a detector's single `[N, 15]` float32 output, each row
 * `[x1, y1, x2, y2, score, lx, ly, rx, ry, nx, ny, mlx, mly, mrx, mry]` in letterboxed input pixels.
 * Keypoint order is the left eye, right eye, nose and left and right mouth corners.
 */
object Boxes15 {
    const val MAX_FACES = 100

    private const val ROW = 15
    private const val KEYPOINT_COLUMNS = 10

    fun decode(
        output: FloatArray,
        letterbox: Letterbox,
        scoreThreshold: Float = 0.45f,
        iouThreshold: Float = 0.40f,
        maxFaces: Int = MAX_FACES,
    ): Detection {
        require(output.size % ROW == 0) { "${output.size} values are not $ROW-value rows" }
        require(scoreThreshold.isFinite()) { "Invalid score threshold: $scoreThreshold" }
        require(iouThreshold.isFinite()) { "Invalid IoU threshold: $iouThreshold" }
        require(maxFaces > 0) { "Max faces must be positive: $maxFaces" }

        var best = 0f
        val found = ArrayList<Candidate>()
        val rows = output.size / ROW
        for (row in 0 until rows) {
            val at = row * ROW
            val score = output[at + 4]
            if (!score.isFinite()) continue
            if (score > best) best = score
            if (score < scoreThreshold) continue
            var valid = true
            for (column in 0 until ROW) {
                if (!output[at + column].isFinite()) {
                    valid = false
                    break
                }
            }
            if (!valid) continue
            val x1 = output[at]
            val y1 = output[at + 1]
            val x2 = output[at + 2]
            val y2 = output[at + 3]
            if (x2 <= x1 || y2 <= y1) continue
            val points = FloatArray(KEYPOINT_COLUMNS) { output[at + 5 + it] }
            found += Candidate(x1, y1, x2, y2, score, points)
        }

        found.sortByDescending { it.score }
        val kept = ArrayList<Candidate>()
        for (candidate in found) {
            if (kept.size >= maxFaces) break
            if (kept.none { iou(it, candidate) >= iouThreshold }) kept += candidate
        }

        val faces =
            kept.map { candidate ->
                DetectedFace(
                    (letterbox.x(candidate.x1) / letterbox.width).coerceIn(0f, 1f),
                    (letterbox.y(candidate.y1) / letterbox.height).coerceIn(0f, 1f),
                    (letterbox.x(candidate.x2) / letterbox.width).coerceIn(0f, 1f),
                    (letterbox.y(candidate.y2) / letterbox.height).coerceIn(0f, 1f),
                    List(DetectedFace.KEYPOINTS) { keypoint ->
                        DetectedFace.Point(
                            letterbox.x(candidate.points[keypoint * 2]) / letterbox.width,
                            letterbox.y(candidate.points[keypoint * 2 + 1]) / letterbox.height,
                        )
                    },
                    candidate.score,
                )
            }
        return Detection(faces, best)
    }

    private class Candidate(
        val x1: Float,
        val y1: Float,
        val x2: Float,
        val y2: Float,
        val score: Float,
        val points: FloatArray,
    )

    private fun iou(a: Candidate, b: Candidate): Float {
        val width = max(0f, min(a.x2, b.x2) - max(a.x1, b.x1))
        val height = max(0f, min(a.y2, b.y2) - max(a.y1, b.y1))
        val intersection = width * height
        val union =
            max(0f, a.x2 - a.x1) * max(0f, a.y2 - a.y1) +
                max(0f, b.x2 - b.x1) * max(0f, b.y2 - b.y1) - intersection
        return if (union > 0f) intersection / union else 0f
    }
}

@EngineInternal
fun iou(a: FloatArray, b: FloatArray): Float {
    val width = max(0f, min(a[2], b[2]) - max(a[0], b[0]))
    val height = max(0f, min(a[3], b[3]) - max(a[1], b[1]))
    val intersection = width * height
    val union = (a[2] - a[0]) * (a[3] - a[1]) + (b[2] - b[0]) * (b[3] - b[1]) - intersection
    return if (union > 0f) intersection / union else 0f
}
