// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.analysis

import `in`.onpy.lightview.engine.models.DetectedFace
import `in`.onpy.lightview.engine.models.Pixels
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

class FacesTest {
    @Test
    fun `a chip puts the face's keypoints where the template has them`() {
        // A photo whose red channel is x and green is y, and a face at twice the template's size.
        val w = 256
        val h = 256
        val rgb = ByteArray(w * h * 3)
        for (y in 0 until h) {
            for (x in 0 until w) {
                rgb[(y * w + x) * 3] = x.toByte()
                rgb[(y * w + x) * 3 + 1] = y.toByte()
            }
        }
        val image = Pixels(w, h, rgb)
        val points = Faces.TEMPLATE_112.map { DetectedFace.Point(it.x * 2 + 10, it.y * 2 + 5) }

        val chip = Align.chip(image, points, Faces.TEMPLATE_112, 112)

        for ((t, p) in Faces.TEMPLATE_112.zip(points)) {
            val at = (t.y.toInt() * 112 + t.x.toInt()) * 3
            val x = chip.rgb[at].toInt() and 0xFF
            val y = chip.rgb[at + 1].toInt() and 0xFF
            assertTrue(abs(x - p.x) <= 2.5 && abs(y - p.y) <= 2.5, "template $t sampled ($x, $y), expected near $p")
        }
    }

    @Test
    fun `scaling averages the pixels each new one covers, and never enlarges`() {
        // 2x2: black, white / white, black, red channel only.
        val block = Pixels(2, 2, byteArrayOf(0, 0, 0, -1, 0, 0, -1, 0, 0, 0, 0, 0))

        val one = block.scaledTo(1)
        assertEquals(1, one.width)
        assertEquals(1, one.height)
        assertEquals(128, one.rgb[0].toInt() and 0xFF)
        assertEquals(0, one.rgb[1].toInt())
        assertSame(block, block.scaledTo(10))
    }

    @Test
    fun `stretching matches OpenCV at a ratio that isn't whole, and clamps at the edges`() {
        // Expected values from cv2.resize(..., interpolation=cv2.INTER_LINEAR) on the same rows.
        val wide = Pixels(360, 1, ByteArray(360 * 3) { if (it % 3 == 0) ((it / 3 * 37) % 256).toByte() else 0 })
        val narrow = wide.stretchedTo(224, 1).reds()
        assertEquals(listOf(11, 71, 130, 190, 62, 53, 112, 171), narrow.take(8))
        assertEquals(listOf(37, 97, 156, 216), narrow.takeLast(4))
        assertEquals(28427, narrow.sum())

        val three = Pixels(3, 1, byteArrayOf(0, 0, 0, 100, 0, 0, -56, 0, 0))
        assertEquals(List(3) { listOf(0, 40, 100, 160, 200) }.flatten(), three.stretchedTo(5, 3).reds())
    }

    private fun Pixels.reds() = rgb.filterIndexed { i, _ -> i % 3 == 0 }.map { it.toInt() and 0xFF }

    @Test
    fun `scaling gives the same bytes as the plain area average, as the Python side computes it`() {
        val random = java.util.Random(7)
        for (
        (w, h, long) in
        listOf(Triple(641, 483, 640), Triple(483, 641, 640), Triple(1000, 777, 333), Triple(97, 31, 10))
        ) {
            val image = Pixels(w, h, ByteArray(w * h * 3).also(random::nextBytes))

            val scaled = image.scaledTo(long)

            val expected = areaAverage(image, long)
            assertEquals(expected.width to expected.height, scaled.width to scaled.height)
            assertContentEquals(expected.rgb, scaled.rgb)
        }
    }

    private fun areaAverage(image: Pixels, longSide: Int): Pixels {
        val long = maxOf(image.width, image.height)
        val w = maxOf(1, (image.width * longSide.toDouble() / long).roundToInt())
        val h = maxOf(1, (image.height * longSide.toDouble() / long).roundToInt())

        fun average(from: Int, to: Int, at: Int, add: (Int, Double) -> Unit) {
            val start = at.toDouble() * from / to
            val end = (at + 1).toDouble() * from / to
            for (i in start.toInt() until minOf(ceil(end).toInt(), from)) {
                add(i, (minOf(i + 1.0, end) - maxOf(i.toDouble(), start)) / (end - start))
            }
        }
        val across = DoubleArray(w * 3)
        val acc = DoubleArray(w * 3)
        val out = ByteArray(w * h * 3)
        for (y in 0 until h) {
            acc.fill(0.0)
            average(image.height, h, y) { row, weight ->
                across.fill(0.0)
                for (x in 0 until w) {
                    average(image.width, w, x) { col, share ->
                        for (c in 0 until 3) {
                            across[x * 3 + c] += share * (image.rgb[(row * image.width + col) * 3 + c].toInt() and 0xFF)
                        }
                    }
                }
                for (i in acc.indices) acc[i] += weight * across[i]
            }
            for (i in acc.indices) out[y * w * 3 + i] = (acc[i] + 0.5).toInt().coerceIn(0, 255).toByte()
        }
        return Pixels(w, h, out)
    }
}
