// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

import `in`.onpy.lightview.engine.user.FaceBox
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The face pipeline's pure parts, around the two models People runs:
 * - [Scrfd]: the detector's input from a photo, and its outputs decoded into faces;
 * - [Align]: each face fitted to the matcher's 5-point template and cut out as a chip.
 *
 * Written from InsightFace's published model layouts and ArcFace's published template; checked
 * against the reference implementation's measurements.
 */
object Faces {
    /** ArcFace's published 5-point template in its 112 px chip. */
    val ARCFACE_112: List<DetectedFace.Point> =
        listOf(
            DetectedFace.Point(38.2946f, 51.6963f),
            DetectedFace.Point(73.5318f, 51.5014f),
            DetectedFace.Point(56.0252f, 71.7366f),
            DetectedFace.Point(41.5493f, 92.3655f),
            DetectedFace.Point(70.7299f, 92.2041f),
        )

    /** [ARCFACE_112] for a chip of [side] pixels. */
    fun arcface(side: Int): List<DetectedFace.Point> =
        ARCFACE_112.map { DetectedFace.Point(it.x * side / 112f, it.y * side / 112f) }

    /** The overlap at which a face found now is one found before, or one the user chose. */
    const val SAME_FACE = 0.5f

    /** Intersection over union of boxes [a] and [b], each `x0, y0, x1, y1`: 1 for the same box, 0 for boxes apart. */
    fun iou(a: FloatArray, b: FloatArray): Float {
        val w = max(0f, min(a[2], b[2]) - max(a[0], b[0]))
        val h = max(0f, min(a[3], b[3]) - max(a[1], b[1]))
        val inter = w * h
        val union = (a[2] - a[0]) * (a[3] - a[1]) + (b[2] - b[0]) * (b[3] - b[1]) - inter
        return if (union > 0) inter / union else 0f
    }
}

/** Exact, as thousandths are small whole numbers. */
val FaceBox.edges: FloatArray get() = floatArrayOf(x0.toFloat(), y0.toFloat(), x1.toFloat(), y1.toFloat())

/**
 * InsightFace's SCRFD detectors: a square input of [contract]'s side, fed as its mean and std;
 * strides 8, 16 and 32, two anchors per cell, a score, four box distances and five keypoints
 * per anchor, distances in stride units. Scores under [floor] are dropped ([FLOOR] as measured
 * for People's faces), boxes overlapping a better one by [OVERLAP] or more are dropped, and
 * at most [MAX_FACES] stay.
 */
class Scrfd(private val contract: ModelPack.Contract, private val floor: Float) {
    private val side = contract.width

    /** At the top left of a black square, channels first. */
    fun input(image: Pixels): FloatArray {
        require(
            image.width <= side && image.height <= side,
        ) { "Scale the photo to a long side of at most $side first" }
        val mean = contract.mean
        val std = contract.std
        val plane = side * side
        val normalised = FloatArray(256) { (it - mean) / std }
        // Black padding, normalised as every other pixel is.
        val out = FloatArray(3 * plane) { normalised[0] }
        for (y in 0 until image.height) {
            for (x in 0 until image.width) {
                val from = (y * image.width + x) * 3
                val to = y * side + x
                for (c in 0 until 3) out[c * plane + to] = normalised[image.rgb[from + c].toInt() and 0xFF]
            }
        }
        return out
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
                if (scores[a] < floor) continue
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
            if (kept.none { Faces.iou(it.box, c.box) >= OVERLAP }) kept += c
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
        const val FLOOR = 0.5f
        const val MAX_FACES = 100
        private const val OVERLAP = 0.4f
        private val STRIDES = intArrayOf(8, 16, 32)
        private const val ANCHORS = 2
    }
}

object Align {
    /**
     * Umeyama's least-squares fit in closed form: with points centred and read as complex numbers, the
     * scaled rotation is Σ to·conj(from) / Σ |from|², which can't reflect.
     */
    fun similarity(from: List<DetectedFace.Point>, to: List<DetectedFace.Point>): FloatArray {
        require(from.size == to.size && from.size >= 2) { "Need matching points" }
        val fx = from.map { it.x.toDouble() }.average()
        val fy = from.map { it.y.toDouble() }.average()
        val tx = to.map { it.x.toDouble() }.average()
        val ty = to.map { it.y.toDouble() }.average()
        var re = 0.0
        var im = 0.0
        var norm = 0.0
        for (i in from.indices) {
            val sx = from[i].x - fx
            val sy = from[i].y - fy
            val dx = to[i].x - tx
            val dy = to[i].y - ty
            re += dx * sx + dy * sy
            im += dy * sx - dx * sy
            norm += sx * sx + sy * sy
        }
        require(norm > 0) { "The points are all in one place" }
        val a = re / norm
        val b = im / norm
        return floatArrayOf(
            a.toFloat(),
            (-b).toFloat(),
            (tx - a * fx + b * fy).toFloat(),
            b.toFloat(),
            a.toFloat(),
            (
                ty -
                    b * fx -
                    a * fy
            ).toFloat(),
        )
    }

    /**
     * A face larger than the chip is averaged over n × n samples per pixel, so a big face in a 1440 px
     * master doesn't alias.
     */
    fun chip(image: Pixels, points: List<DetectedFace.Point>, template: List<DetectedFace.Point>, side: Int): Pixels {
        val m = similarity(points, template)
        // Inverse of x' = a·x - b·y + tx, y' = b·x + a·y + ty.
        val a = m[0]
        val b = m[3]
        val det = a * a + b * b
        val n = ceil(1 / sqrt(det)).toInt().coerceIn(1, MAX_SAMPLES)
        val sum = FloatArray(3)
        val one = ByteArray(3)
        val out = ByteArray(side * side * 3)
        for (y in 0 until side) {
            for (x in 0 until side) {
                sum.fill(0f)
                for (j in 0 until n) {
                    for (i in 0 until n) {
                        val u = x + (i + 0.5f) / n - 0.5f - m[2]
                        val v = y + (j + 0.5f) / n - 0.5f - m[5]
                        sample(image, (a * u + b * v) / det, (-b * u + a * v) / det, one, 0)
                        for (c in 0 until 3) sum[c] += one[c].toInt() and 0xFF
                    }
                }
                val at = (y * side + x) * 3
                for (c in 0 until 3) out[at + c] = (sum[c] / (n * n) + 0.5f).toInt().coerceIn(0, 255).toByte()
            }
        }
        return Pixels(side, side, out)
    }

    /** Samples per side of a chip pixel at most, when shrinking. */
    private const val MAX_SAMPLES = 8

    /** [face]'s keypoints in [image]'s pixels. */
    fun pointsIn(image: Pixels, face: DetectedFace): List<DetectedFace.Point> =
        face.keypoints.map { DetectedFace.Point(it.x * image.width, it.y * image.height) }

    private fun sample(image: Pixels, x: Float, y: Float, out: ByteArray, at: Int) {
        val fx = floor(x)
        val fy = floor(y)
        val ax = x - fx
        val ay = y - fy
        val ix = fx.toInt()
        val iy = fy.toInt()
        for (c in 0 until 3) {
            val top = channel(image, ix, iy, c) * (1 - ax) + channel(image, ix + 1, iy, c) * ax
            val bottom = channel(image, ix, iy + 1, c) * (1 - ax) + channel(image, ix + 1, iy + 1, c) * ax
            out[at + c] = (top * (1 - ay) + bottom * ay + 0.5f).toInt().coerceIn(0, 255).toByte()
        }
    }

    private fun channel(image: Pixels, x: Int, y: Int, c: Int): Float =
        if (x !in 0 until image.width ||
            y !in 0 until image.height
        ) {
            0f
        } else {
            (image.rgb[(y * image.width + x) * 3 + c].toInt() and 0xFF).toFloat()
        }
}
