// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.analysis

import `in`.onpy.lightview.engine.models.DetectedFace
import `in`.onpy.lightview.engine.models.Pixels
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * What a closer look at a face measures, for choosing the one that stands for a person. Skin, mouths and noses differ
 * between people, so [light], [mouth] and [nod] say something only beside the person's other faces.
 *
 * @property eyes how sharp the eyes are, the worse one weighing more
 * @property light the skin's mean brightness, 0 to 255; [sides] how much one half differs from the other, [blown] the
 *   share burnt out
 * @property grain what is left on the cheeks once they are smoothed, none on a clean photo
 * @property mouth its width over the eyes' distance: a smile widens it
 * @property nod positive looking down, but a smile's raised corners read so too
 * @property roll how far the head leans, in degrees
 * @property off how far the photo's edge moves the round cover off the face, over its side
 * @property beside the share of the round cover other faces take
 */
data class FaceLook(
    val eyes: Float,
    val light: Float,
    val sides: Float,
    val blown: Float,
    val grain: Float,
    val mouth: Float,
    val nod: Float,
    val roll: Float,
    val off: Float,
    val beside: Float,
) {
    companion object {
        /** Bump when a measure changes: faces are looked at again, from what is kept. */
        const val VERSION = 1L

        /** The kept preview's long side; a phone's original is read at this size too. */
        const val SIDE = 1440

        /** Twice the comparer's chip, where the eyes are about 70 pixels apart. */
        private const val CHIP = 224

        /** The round cover is cut from the face's box widened by this (FaceCrops). */
        private const val COVER = 1.6f

        private val EYES = listOf(77 to 103, 147 to 103)

        /** Face [at] of all [faces] found in [photo]. */
        fun of(photo: Pixels, faces: List<DetectedFace>, at: Int): FaceLook {
            val points = Align.pointsIn(photo, faces[at])
            val chip = Grey(Align.chip(photo, points, Faces.template(CHIP), CHIP))
            val eyes = EYES.map { (x, y) -> chip.edges(x - 28, y - 20, x + 28, y + 20) }.sorted()
            val skin = chip.values(50, 70, 174, 200)
            val light = skin.average().toFloat()
            val left = chip.values(50, 70, 112, 200).average()
            val right = chip.values(112, 70, 174, 200).average()
            val upright = Align.upright(points, Faces.TEMPLATE_112)
            val (leftEye, rightEye) = points
            val (off, beside) = framing(photo, faces, at)
            return FaceLook(
                eyes = 0.65f * eyes[0] + 0.35f * eyes[1],
                light = light,
                sides = (abs(left - right) / max(1f, light)).toFloat(),
                blown = skin.count { it > 245 }.toFloat() / skin.size,
                grain = chip.grain(),
                mouth = (upright[4].x - upright[3].x) / max(1e-3f, upright[1].x - upright[0].x),
                nod = FaceQuality.pitch(upright, Faces.TEMPLATE_112),
                roll = Math.toDegrees(atan2(rightEye.y - leftEye.y, rightEye.x - leftEye.x).toDouble()).toFloat(),
                off = off,
                beside = beside,
            )
        }

        private fun framing(photo: Pixels, faces: List<DetectedFace>, at: Int): Pair<Float, Float> {
            val (w, h) = photo.width.toFloat() to photo.height.toFloat()
            val face = faces[at]
            val wanted = max((face.right - face.left) * w, (face.bottom - face.top) * h) * COVER
            val side = min(wanted, min(w, h))
            val (cx, cy) = (face.left + face.right) / 2 * w to (face.top + face.bottom) / 2 * h
            val x = (cx - side / 2).coerceIn(0f, w - side)
            val y = (cy - side / 2).coerceIn(0f, h - side)
            val moved = max(abs(x + side / 2 - cx), abs(y + side / 2 - cy)) / wanted
            val others =
                faces.filterIndexed { i, _ -> i != at }.sumOf {
                    val across = min(it.right * w, x + side) - max(it.left * w, x)
                    val down = min(it.bottom * h, y + side) - max(it.top * h, y)
                    (max(0f, across) * max(0f, down)).toDouble()
                }
            return moved + 1 - side / wanted to (others / (side * side)).toFloat()
        }
    }
}

private class Grey(image: Pixels) {
    private val side = image.width

    private val at =
        FloatArray(side * side) {
            val i = it * 3
            (
                0.299f * (image.rgb[i].toInt() and 0xFF) + 0.587f * (image.rgb[i + 1].toInt() and 0xFF) +
                    0.114f * (image.rgb[i + 2].toInt() and 0xFF) + 0.5f
            ).toInt().toFloat()
        }

    fun values(x0: Int, y0: Int, x1: Int, y1: Int): FloatArray {
        val w = x1 - x0
        return FloatArray(w * (y1 - y0)) { at[(y0 + it / w) * side + x0 + it % w] }
    }

    /** The variance of the Laplacian, as [FaceQuality.sharpness]. */
    fun edges(x0: Int, y0: Int, x1: Int, y1: Int): Float {
        var sum = 0.0
        var squares = 0.0
        for (y in y0 + 1 until y1 - 1) {
            for (x in x0 + 1 until x1 - 1) {
                val i = y * side + x
                val l = (at[i - 1] + at[i + 1] + at[i - side] + at[i + side] - 4 * at[i]).toDouble()
                sum += l
                squares += l * l
            }
        }
        val n = (x1 - x0 - 2) * (y1 - y0 - 2)
        return (squares / n - sum / n * (sum / n)).toFloat()
    }

    /** The median difference from their blur, on both cheeks. */
    fun grain(): Float {
        val differences =
            (cheek(50, 85) + cheek(140, 175)).also { it.sort() }
        return (differences[(differences.size - 1) / 2] + differences[differences.size / 2]) / 2
    }

    private fun cheek(x0: Int, x1: Int): FloatArray {
        val w = x1 - x0
        return FloatArray(w * 35) {
            val (x, y) = x0 + it % w to 125 + it / w
            var blurred = 0f
            for (j in -REACH..REACH) {
                var row = 0f
                for (i in -REACH..REACH) row += BLUR[i + REACH] * at[(y + j) * side + x + i]
                blurred += BLUR[j + REACH] * row
            }
            abs(at[y * side + x] - blurred)
        }
    }

    private companion object {
        const val REACH = 6

        /** A Gaussian of 1.5 pixels. */
        val BLUR =
            FloatArray(2 * REACH + 1) { exp(-(it - REACH) * (it - REACH) / (2 * 1.5f * 1.5f)) }.let { k ->
                val sum = k.sum()
                FloatArray(k.size) { k[it] / sum }
            }
    }
}
