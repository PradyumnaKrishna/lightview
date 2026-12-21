// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.analysis

import `in`.onpy.lightview.engine.models.Component
import `in`.onpy.lightview.engine.models.DetectedFace
import `in`.onpy.lightview.engine.models.ModelCatalog
import `in`.onpy.lightview.engine.models.Pixels
import `in`.onpy.lightview.engine.models.Role
import `in`.onpy.lightview.engine.models.Scrfd
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

class FacesTest {
    private val photo = Pixels(640, 480, ByteArray(640 * 480 * 3))
    private val scrfd =
        Scrfd(
            ModelCatalog.RELEASE
                .packFor(Component.People)
                .model(Role.FaceDetector)
                .image,
        )

    private fun outputs(hit: (List<FloatArray>) -> Unit): List<FloatArray> {
        val cells = listOf(80, 40, 20).map { it * it * 2 }
        val scores = cells.map { FloatArray(it) }
        val boxes = cells.map { FloatArray(it * 4) }
        val points = cells.map { FloatArray(it * 10) }
        return (scores + boxes + points).also(hit)
    }

    /** Sets anchor [a] of stride 8 to [score], a box [d] stride units around its cell, keypoints at its centre. */
    private fun face(o: List<FloatArray>, a: Int, score: Float, d: Float = 4f) {
        o[0][a] = score
        for (k in 0 until 4) o[3][a * 4 + k] = d
    }

    @Test
    fun `a confident anchor becomes a face around its cell, in fractions of the photo`() {
        // Anchor 2 * (row 10 * 80 + column 20): the cell at (160, 80) in the 640 px input.
        val a = 2 * (10 * 80 + 20)
        val f = scrfd.decode(outputs { face(it, a, 0.9f) }, photo).faces.single()
        assertEquals(128f / 640, f.left, 1e-4f)
        assertEquals(48f / 480, f.top, 1e-4f)
        assertEquals(192f / 640, f.right, 1e-4f)
        assertEquals(112f / 480, f.bottom, 1e-4f)
    }

    @Test
    fun `of two overlapping faces only the more confident stays, and weak ones are dropped`() {
        val a = 2 * (10 * 80 + 20)
        val detection =
            scrfd.decode(
                outputs {
                    face(it, a, 0.7f)
                    face(it, a + 2, 0.95f) // the next cell along, almost the same box
                    face(it, 2 * (50 * 80 + 60), 0.3f) // below the floor
                },
                photo,
            )

        assertEquals(listOf(0.95f), detection.faces.map { it.score })
    }

    @Test
    fun `a photo with only anchors under the floor has no face and keeps its best score`() {
        val detection = scrfd.decode(outputs { face(it, 2 * (10 * 80 + 20), 0.45f) }, photo)

        assertEquals(emptyList(), detection.faces)
        assertEquals(0.45f, detection.best)
    }

    @Test
    fun `more faces than the cap keep the best ones`() {
        // 120 apart cells in a row, the nth scoring 0.5 + n / 1000, boxes too small to touch.
        val detection =
            scrfd.decode(
                outputs { o -> for (n in 0 until 120) face(o, 2 * (10 * 80 + n), 0.5f + n / 1000f, d = 0.5f) },
                photo,
            )

        assertEquals(Scrfd.MAX_FACES, detection.faces.size)
        assertEquals(0.619f, detection.faces.first().score, 1e-6f)
        assertEquals(0.52f, detection.faces.last().score, 1e-6f)
    }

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
        val points = Faces.ARCFACE_112.map { DetectedFace.Point(it.x * 2 + 10, it.y * 2 + 5) }

        val chip = Align.chip(image, points, Faces.ARCFACE_112, 112)

        for ((t, p) in Faces.ARCFACE_112.zip(points)) {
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
