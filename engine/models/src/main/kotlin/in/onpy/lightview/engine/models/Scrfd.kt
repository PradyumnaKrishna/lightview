// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.models

import `in`.onpy.lightview.engine.common.EngineInternal
import kotlin.math.max
import kotlin.math.min

/**
 * InsightFace's SCRFD layout: strides 8, 16 and 32, two anchors per cell, each with a score, four box
 * distances and five keypoints in stride units.
 */
class Scrfd(private val contract: ModelPack.Contract.Image) {
    private val side = contract.width

    /** At the top left of a black square, channels first. */
    fun input(image: Pixels): FloatArray {
        require(image.width <= side && image.height <= side) { "Scale the photo to a long side of at most $side first" }
        return FloatArray(3 * contract.width * contract.height).also { image.planes(contract, it) }
    }

    fun decode(outputs: List<FloatArray>, image: Pixels): Detection {
        require(outputs.size == 9) { "SCRFD gives 9 outputs, got ${outputs.size}" }
        val found = mutableListOf<Candidate>()
        var best = 0f
        for ((i, stride) in STRIDES.withIndex()) {
            val scores = outputs[i]
            val boxes = outputs[i + 3]
            val points = outputs[i + 6]
            val cells = side / stride
            require(
                scores.size == cells * cells * ANCHORS,
            ) { "Stride $stride: ${scores.size} scores for $cells² cells" }
            for (a in scores.indices) {
                if (scores[a] > best) best = scores[a]
                if (scores[a] < FLOOR) continue
                val cell = a / ANCHORS
                val cx = (cell % cells) * stride.toFloat()
                val cy = (cell / cells) * stride.toFloat()
                val box =
                    floatArrayOf(
                        cx - boxes[a * 4] * stride,
                        cy - boxes[a * 4 + 1] * stride,
                        cx + boxes[a * 4 + 2] * stride,
                        cy + boxes[a * 4 + 3] * stride,
                    )
                val kps =
                    List(DetectedFace.KEYPOINTS) { k ->
                        floatArrayOf(
                            cx + points[a * 10 + k * 2] * stride,
                            cy + points[a * 10 + k * 2 + 1] * stride,
                        )
                    }
                found += Candidate(box, kps, scores[a])
            }
        }
        // Non-maximum suppression.
        val kept = mutableListOf<Candidate>()
        for (c in found.sortedByDescending { it.score }) {
            if (kept.none { iou(it.box, c.box) >= OVERLAP }) kept += c
            if (kept.size == MAX_FACES) break
        }
        val w = image.width.toFloat()
        val h = image.height.toFloat()
        val faces =
            kept.map { c ->
                DetectedFace(
                    (c.box[0] / w).coerceIn(0f, 1f),
                    (c.box[1] / h).coerceIn(0f, 1f),
                    (c.box[2] / w).coerceIn(0f, 1f),
                    (c.box[3] / h).coerceIn(0f, 1f),
                    c.points.map { DetectedFace.Point(it[0] / w, it[1] / h) },
                    c.score,
                )
            }
        return Detection(faces, best)
    }

    private class Candidate(val box: FloatArray, val points: List<FloatArray>, val score: Float)

    companion object {
        private const val FLOOR = 0.5f
        const val MAX_FACES = 100
        private const val OVERLAP = 0.4f
        private val STRIDES = intArrayOf(8, 16, 32)
        private const val ANCHORS = 2
    }
}

@EngineInternal
fun iou(a: FloatArray, b: FloatArray): Float {
    val w = max(0f, min(a[2], b[2]) - max(a[0], b[0]))
    val h = max(0f, min(a[3], b[3]) - max(a[1], b[1]))
    val inter = w * h
    val union = (a[2] - a[0]) * (a[3] - a[1]) + (b[2] - b[0]) * (b[3] - b[1]) - inter
    return if (union > 0) inter / union else 0f
}
