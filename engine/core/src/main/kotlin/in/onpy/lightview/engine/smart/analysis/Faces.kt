// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.analysis

import `in`.onpy.lightview.engine.data.identity.FaceBox
import `in`.onpy.lightview.engine.models.DetectedFace
import `in`.onpy.lightview.engine.models.Pixels
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sqrt

/** The five-point alignment template. */
object Faces {
    /** The 5-point template in its 112 px chip. */
    val TEMPLATE_112: List<DetectedFace.Point> =
        listOf(
            DetectedFace.Point(38.2946f, 51.6963f),
            DetectedFace.Point(73.5318f, 51.5014f),
            DetectedFace.Point(56.0252f, 71.7366f),
            DetectedFace.Point(41.5493f, 92.3655f),
            DetectedFace.Point(70.7299f, 92.2041f),
        )

    fun template(side: Int): List<DetectedFace.Point> =
        TEMPLATE_112.map { DetectedFace.Point(it.x * side / 112f, it.y * side / 112f) }

    /** The overlap at which a face found now is one found before, or one the user chose. */
    const val SAME_FACE = 0.5f
}

/** Exact, as thousandths are small whole numbers. */
val FaceBox.edges: FloatArray get() = floatArrayOf(x0.toFloat(), y0.toFloat(), x1.toFloat(), y1.toFloat())

object Align {
    /** [points] in [template]'s frame, where a face's lean and size are gone. */
    fun upright(points: List<DetectedFace.Point>, template: List<DetectedFace.Point>): List<DetectedFace.Point> {
        val m = similarity(points, template)
        return points.map { DetectedFace.Point(m[0] * it.x + m[1] * it.y + m[2], m[3] * it.x + m[4] * it.y + m[5]) }
    }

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

    private const val MAX_SAMPLES = 8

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
