// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.models

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Boxes15Test {
    private fun row(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        score: Float,
        points: FloatArray = floatArrayOf(10f, 20f, 30f, 20f, 20f, 30f, 12f, 40f, 28f, 40f),
    ): FloatArray = floatArrayOf(x1, y1, x2, y2, score) + points

    @Test
    fun `decodes boxes and keypoints, unprojecting the letterbox`() {
        val output = row(120f, 80f, 280f, 200f, 0.9f)
        val letterbox = Letterbox(width = 640, height = 480, scale = 0.5f, padX = 40f, padY = 20f)

        val detection = Boxes15.decode(output, letterbox)

        val face = detection.faces.single()
        assertEquals(0.25f, face.left, 1e-4f)
        assertEquals(0.25f, face.top, 1e-4f)
        assertEquals(0.75f, face.right, 1e-4f)
        assertEquals(0.75f, face.bottom, 1e-4f)
        assertEquals(5, face.keypoints.size)
        // Left eye (10, 20) unprojects to ((10 - 40) / 0.5, (20 - 20) / 0.5) = (-60, 0).
        assertEquals(-60f / 640f, face.keypoints[0].x, 1e-4f)
        assertEquals(0f, face.keypoints[0].y, 1e-4f)
        assertEquals(0.9f, detection.best, 1e-6f)
    }

    @Test
    fun `drops NaN, invalid and weak rows and keeps the best raw score`() {
        val nan = row(Float.NaN, 10f, 20f, 30f, 0.95f)
        val inverted = row(50f, 60f, 40f, 70f, 0.9f)
        val weak = row(10f, 10f, 20f, 20f, 0.30f)
        val kept = row(100f, 100f, 180f, 180f, 0.60f)

        val detection = Boxes15.decode(nan + inverted + weak + kept, Letterbox(640, 480))

        assertEquals(listOf(0.60f), detection.faces.map { it.score })
        assertEquals(0.95f, detection.best, 1e-6f)
    }

    @Test
    fun `suppresses overlapping boxes by IoU and keeps the best one`() {
        val low = row(100f, 100f, 200f, 200f, 0.70f)
        val high = row(105f, 105f, 205f, 205f, 0.95f)
        val apart = row(300f, 300f, 350f, 350f, 0.80f)

        val detection = Boxes15.decode(low + high + apart, Letterbox(640, 640))

        assertEquals(listOf(0.95f, 0.80f), detection.faces.map { it.score })
    }

    @Test
    fun `an empty output decodes to no faces`() {
        val detection = Boxes15.decode(FloatArray(0), Letterbox(640, 640))

        assertTrue(detection.faces.isEmpty())
        assertEquals(0f, detection.best)
    }
}
