// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

import kotlin.math.floor
import kotlin.math.max

/**
 * Face chips for a [FaceEmbedder]: a square around each detected face, resampled to the
 * matcher's input size. Until faces are aligned to the matcher's keypoint template (with
 * People), this square crop is what the matcher sees; changing it bumps
 * [Analysis.FACES_VERSION].
 */
object FaceChips {
    /**
     * A [side] × [side] chip of [face] in [image]: the square centred on its box, as wide
     * as its longer edge, sampled bilinearly; outside the image reads as black.
     */
    fun crop(image: Pixels, face: DetectedFace, side: Int): Pixels {
        require(side > 0) { "Empty chip" }
        val cx = (face.left + face.right) / 2 * image.width
        val cy = (face.top + face.bottom) / 2 * image.height
        val extent = max((face.right - face.left) * image.width, (face.bottom - face.top) * image.height)
        val step = extent / side
        val x0 = cx - extent / 2
        val y0 = cy - extent / 2
        val out = ByteArray(side * side * 3)
        for (y in 0 until side) {
            for (x in 0 until side) {
                // The centre of the chip's pixel, in the image's pixel coordinates.
                sample(image, x0 + (x + 0.5f) * step - 0.5f, y0 + (y + 0.5f) * step - 0.5f, out, (y * side + x) * 3)
            }
        }
        return Pixels(side, side, out)
    }

    /** Writes [image]'s colour at ([x], [y]), interpolated between its four nearest pixels, into [out] at [at]. */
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
        if (x !in 0 until image.width || y !in 0 until image.height) {
            0f
        } else {
            (image.rgb[(y * image.width + x) * 3 + c].toInt() and 0xFF).toFloat()
        }
}
