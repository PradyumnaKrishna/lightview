// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

class FaceGraphTest {
    private val random = Random(5)

    private fun unit(): FloatArray {
        val v = FloatArray(32) { random.nextFloat() - 0.5f }
        val n = sqrt(v.fold(0f) { s, x -> s + x * x })
        return FloatArray(v.size) { v[it] / n }
    }

    private fun vectors(all: Map<Long, FloatArray>): FaceGraph.Vectors {
        val ids = all.keys.sorted()
        val encoded = ids.map { Int8Vector.encode(all.getValue(it)) }
        return FaceGraph.Vectors(
            ids.toLongArray(),
            encoded.map { it.first },
            FloatArray(ids.size) { encoded[it].second },
        )
    }

    private fun ids(lists: Map<Long, FaceGraph.Near>) = lists.mapValues { it.value.ids.toList() }

    @Test
    fun `faces added batch by batch have the lists of the whole set made at once`() {
        val all = (1L..60L).associateWith { unit() }
        val stepwise = mutableMapOf<Long, FaceGraph.Near>()
        FaceGraph.update(stepwise, vectors(all.filterKeys { it <= 25 }))
        FaceGraph.update(stepwise, vectors(all.filterKeys { it <= 40 }))
        FaceGraph.update(stepwise, vectors(all))

        val atOnce = mutableMapOf<Long, FaceGraph.Near>()
        FaceGraph.update(atOnce, vectors(all))

        assertEquals(ids(atOnce), ids(stepwise))
    }

    @Test
    fun `a removed face leaves every list`() {
        val all = (1L..30L).associateWith { unit() }
        val lists = mutableMapOf<Long, FaceGraph.Near>()
        FaceGraph.update(lists, vectors(all))

        val (_, gone) = FaceGraph.update(lists, vectors(all - 7L))

        assertEquals(setOf(7L), gone)
        assertEquals(emptyList(), lists.values.filter { 7L in it.ids })
    }

    @Test
    fun `after faces are deleted the lists are those of the faces left, made at once`() {
        val all = (1L..80L).associateWith { unit() }
        val lists = mutableMapOf<Long, FaceGraph.Near>()
        FaceGraph.update(lists, vectors(all))
        val left = all - setOf(3L, 17L, 40L, 41L, 66L)

        FaceGraph.update(lists, vectors(left))

        val atOnce = mutableMapOf<Long, FaceGraph.Near>()
        FaceGraph.update(atOnce, vectors(left))
        assertEquals(ids(atOnce), ids(lists))
    }
}
