// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.people

import `in`.onpy.lightview.engine.models.map
import `in`.onpy.lightview.engine.smart.analysis.left
import `in`.onpy.lightview.engine.smart.derived.Int8Vector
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
    fun `a deleted face whose own list is already gone still leaves every list`() {
        val all = (1L..30L).associateWith { unit() }
        val lists = mutableMapOf<Long, FaceGraph.Near>()
        FaceGraph.update(lists, vectors(all))
        lists.remove(7L)

        FaceGraph.update(lists, vectors(all - 7L))

        val atOnce = mutableMapOf<Long, FaceGraph.Near>()
        FaceGraph.update(atOnce, vectors(all - 7L))
        assertEquals(ids(atOnce), ids(lists))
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

    @Test
    fun `faces added on every core, analysed again and deleted have the lists of one thread to the bit`() {
        val all = (1L..200L).associateWithTo(mutableMapOf()) { unit() }
        val lists = mutableMapOf<Long, FaceGraph.Near>()
        val reference = mutableMapOf<Long, FaceGraph.Near>()

        fun step(faces: Map<Long, FloatArray>) {
            FaceGraph.update(lists, vectors(faces))
            OneThread.update(reference, vectors(faces))
        }
        step(all.filterKeys { it <= 90 })
        step(all.filterKeys { it <= 150 })
        step(all)
        for (id in listOf(12L, 77L, 160L)) {
            all[id] = unit()
            lists.remove(id)
            reference.remove(id)
        }
        all.remove(40L)
        step(all)

        fun bits(lists: Map<Long, FaceGraph.Near>) =
            lists.mapValues { (_, near) -> near.ids.toList() to near.scores.map(java.lang.Float::floatToRawIntBits) }
        assertEquals(bits(reference), bits(lists))
    }

    /** [FaceGraph.update] as it was on one thread, comparing each new face with every face in turn. */
    private object OneThread {
        fun update(lists: MutableMap<Long, FaceGraph.Near>, vectors: FaceGraph.Vectors) {
            val n = vectors.size
            val k = minOf(FaceGraph.K, n - 1)
            lists.keys.retainAll(vectors.ids.toSet())
            val fresh = BooleanArray(n) { vectors.ids[it] !in lists }
            val remake = HashSet<Long>()
            for ((id, near) in lists.entries) {
                val keep =
                    near.ids.indices.filter {
                        vectors.has(
                            near.ids[it],
                        ) && !fresh[vectors.indexOf(near.ids[it])]
                    }
                if (keep.size == near.size) continue
                if (near.ids.any { !vectors.has(it) }) remake += id
                lists[id] =
                    FaceGraph.Near(
                        LongArray(keep.size) { near.ids[keep[it]] },
                        FloatArray(keep.size) { near.scores[keep[it]] },
                    )
            }
            val ids = Array(n) { LongArray(k) }
            val scores = Array(n) { FloatArray(k) }
            val kept = IntArray(n)
            for (i in 0 until n) {
                if (!fresh[i]) continue
                for (j in 0 until n) {
                    if (j == i || (fresh[j] && j < i)) continue
                    val s = vectors.cosine(i, j)
                    kept[i] = insert(ids[i], scores[i], kept[i], k, vectors.ids[j], s)
                    if (fresh[j]) {
                        kept[j] = insert(ids[j], scores[j], kept[j], k, vectors.ids[i], s)
                    } else if (vectors.ids[j] !in remake) {
                        val near = lists.getValue(vectors.ids[j])
                        val grown = near.ids.copyOf(FaceGraph.K) to near.scores.copyOf(FaceGraph.K)
                        val size = insert(grown.first, grown.second, near.size, FaceGraph.K, vectors.ids[i], s)
                        lists[vectors.ids[j]] = FaceGraph.Near(grown.first.copyOf(size), grown.second.copyOf(size))
                    }
                }
            }
            for (i in 0 until n) {
                if (fresh[i]) {
                    lists[vectors.ids[i]] =
                        FaceGraph.Near(ids[i].copyOf(kept[i]), scores[i].copyOf(kept[i]))
                }
            }
            for (id in remake) {
                val i = vectors.indexOf(id)
                val near = LongArray(k)
                val s = FloatArray(k)
                var count = 0
                for (j in 0 until n) if (j != i) count = insert(near, s, count, k, vectors.ids[j], vectors.cosine(i, j))
                lists[id] = FaceGraph.Near(near.copyOf(count), s.copyOf(count))
            }
        }

        private fun insert(ids: LongArray, scores: FloatArray, kept: Int, k: Int, id: Long, s: Float): Int {
            if (kept == k && !beats(s, id, scores[k - 1], ids[k - 1])) return kept
            var at = minOf(kept, k - 1)
            while (at > 0 && beats(s, id, scores[at - 1], ids[at - 1])) {
                scores[at] = scores[at - 1]
                ids[at] = ids[at - 1]
                at--
            }
            scores[at] = s
            ids[at] = id
            return minOf(kept + 1, k)
        }

        private fun beats(s: Float, id: Long, t: Float, other: Long) = s > t || (s == t && id < other)
    }
}
