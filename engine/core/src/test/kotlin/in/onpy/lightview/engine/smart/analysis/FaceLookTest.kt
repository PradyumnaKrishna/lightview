// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.analysis

import `in`.onpy.lightview.engine.models.DetectedFace
import `in`.onpy.lightview.engine.models.Pixels
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FaceLookTest {
    /** A photo in which only the columns [stripes] apart differ; one flat grey for 0. */
    private fun photo(stripes: Int) =
        Pixels(
            SIDE,
            SIDE,
            ByteArray(SIDE * SIDE * 3) {
                val dark = stripes > 0 && it / 3 % SIDE / stripes % 2 == 0
                (if (dark) 60 else 180).toByte()
            },
        )

    /** An upright face [size] wide in thousandths of the photo, its middle at [x], [y]. */
    private fun face(x: Float, y: Float, size: Float = 0.2f): DetectedFace {
        val (left, top) = x - size / 2 to y - size / 2
        val points = Faces.TEMPLATE_112.map { DetectedFace.Point(left + it.x / 112 * size, top + it.y / 112 * size) }
        return DetectedFace(left, top, left + size, top + size, points, score = 0.9f)
    }

    private fun look(vararg faces: DetectedFace, stripes: Int = 0) = FaceLook.of(photo(stripes), faces.toList(), 0)

    @Test
    fun `eyes with detail look sharper than eyes without`() {
        val face = face(0.5f, 0.5f)

        assertTrue(look(face, stripes = 4).eyes > 10 * look(face).eyes.coerceAtLeast(1f))
    }

    @Test
    fun `a round cover tells how far the photo's edge pushes it off the face`() {
        assertEquals(0f, look(face(0.5f, 0.5f)).off, 0.001f)
        assertTrue(look(face(0.1f, 0.5f)).off > 0.1f)
    }

    @Test
    fun `a cover tells how much of it is someone else's face`() {
        assertEquals(0f, look(face(0.3f, 0.5f), face(0.8f, 0.5f)).beside)
        assertTrue(look(face(0.3f, 0.5f), face(0.45f, 0.5f)).beside > 0.1f)
    }

    private companion object {
        const val SIDE = 600
    }
}
