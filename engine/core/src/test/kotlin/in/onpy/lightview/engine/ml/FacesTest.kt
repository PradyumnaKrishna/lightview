// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FacesTest {
    private val photo = Pixels(640, 480, ByteArray(640 * 480 * 3))
    private val scrfd =
        Scrfd(
            ModelCatalog.RELEASE
                .packFor(Component.People)
                .model(Role.FaceDetector)
                .contract,
            Scrfd.FLOOR,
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
        val faces = scrfd.decode(outputs { face(it, a, 0.9f) }, photo)

        val f = faces.single()
        assertEquals(128f / 640, f.left, 1e-4f)
        assertEquals(48f / 480, f.top, 1e-4f)
        assertEquals(192f / 640, f.right, 1e-4f)
        assertEquals(112f / 480, f.bottom, 1e-4f)
    }

    @Test
    fun `of two overlapping faces only the more confident stays, and weak ones are dropped`() {
        val a = 2 * (10 * 80 + 20)
        val faces =
            scrfd.decode(
                outputs {
                    face(it, a, 0.7f)
                    face(it, a + 2, 0.95f) // the next cell along, almost the same box
                    face(it, 2 * (50 * 80 + 60), 0.3f) // below the floor
                },
                photo,
            )

        assertEquals(listOf(0.95f), faces.map { it.score })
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
}
