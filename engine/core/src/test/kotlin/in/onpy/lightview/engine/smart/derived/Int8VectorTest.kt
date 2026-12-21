// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.derived

import `in`.onpy.lightview.engine.models.ModelKey
import `in`.onpy.lightview.engine.smart.analysis.ImageSet
import `in`.onpy.lightview.engine.smart.people.FaceGraph
import kotlin.test.Test
import kotlin.test.assertEquals

class Int8VectorTest {
    private val a = ByteArray(512) { (it * 37 % 255 - 127).toByte() }
    private val b = ByteArray(512) { (it * 91 % 255 - 127).toByte() }
    private val query = FloatArray(512) { (it * 7919 % 1001 - 500) / 997f }

    // Stored neighbour scores were made with these values, so a dot must not move them unseen.
    @Test
    fun `the int8 dots give the values stored scores were made with, bit for bit`() {
        val faces = FaceGraph.Vectors(longArrayOf(1, 2), listOf(a, b), floatArrayOf(0.013f, 0.021f))
        val images = ImageVectorStore.Vectors(ImageSet(ModelKey("m:00000000"), 1)).apply { put("a", a, 1f) }

        assertEquals(-318421, Int8Vector.dot(a, b))
        assertEquals(1116389787, Int8Vector.dot(a, query).toRawBits())
        assertEquals(1063707636, faces.dot(0, query).toRawBits())
        assertEquals(-1028793443, faces.cosine(0, 1).toRawBits())
        assertEquals(
            1093208602,
            images.scores(UnitVector.of(query)!!.first, Float.NEGATIVE_INFINITY).getValue("a").toRawBits(),
        )
    }
}
