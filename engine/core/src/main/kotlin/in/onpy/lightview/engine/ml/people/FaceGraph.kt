// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

import java.nio.ByteBuffer

/**
 * Each face's [K] nearest other faces by cosine, kept as faces come and go, so grouping
 * ([FaceGroups]) never compares every face with every other: adding a batch's faces costs
 * one pass over the library per new face, and removing faces only drops them from lists.
 *
 * Lists are exact for the faces present: a face added later enters every list it beats, each
 * pair is compared once, and a list that lost a face deleted from the library is made again over
 * every face. A face whose vector changed (analysed again, keeping its ID) has its list dropped
 * by the store, and is taken out of every list and added again, entering the lists it beats.
 *
 * Ties break by the lower face ID, so the same faces give the same lists whatever batches they
 * came in, on any phone.
 */
object FaceGraph {
    /** Neighbours kept per face. Changing it needs every face analysed again (`Analysis.FACES_VERSION`). */
    const val K = 32

    class Near(val ids: LongArray, val scores: FloatArray) {
        val size: Int get() = ids.size

        /** As stored: per entry the ID (8 bytes) and cosine (4 bytes), big-endian. */
        fun encode(): ByteArray {
            val out = ByteBuffer.allocate(size * ENTRY)
            for (i in 0 until size) out.putLong(ids[i]).putFloat(scores[i])
            return out.array()
        }

        companion object {
            fun decode(bytes: ByteArray): Near {
                val buffer = ByteBuffer.wrap(bytes)
                val n = bytes.size / ENTRY
                val ids = LongArray(n)
                val scores = FloatArray(n)
                for (i in 0 until n) {
                    ids[i] = buffer.getLong()
                    scores[i] = buffer.getFloat()
                }
                return Near(ids, scores)
            }

            private const val ENTRY = 12
        }
    }

    class Vectors(val ids: LongArray, val bytes: List<ByteArray>, val scales: FloatArray) {
        val size: Int get() = ids.size

        /** The vectors' length (0 with none). */
        val dimension: Int get() = bytes.firstOrNull()?.size ?: 0

        /** Whether face [id] has a vector here. */
        fun has(id: Long): Boolean = ids.binarySearch(id) >= 0

        fun indexOf(id: Long): Int {
            val i = ids.binarySearch(id)
            require(i >= 0) { "No vector for face $id" }
            return i
        }

        /** Adds vector [i] to [sum]. */
        fun addTo(sum: FloatArray, i: Int) {
            val b = bytes[i]
            val s = scales[i]
            for (d in b.indices) sum[d] += b[d] * s
        }

        fun dot(i: Int, other: FloatArray): Float {
            val b = bytes[i]
            var sum = 0f
            for (d in b.indices) sum += b[d] * other[d]
            return sum * scales[i]
        }

        fun cosine(i: Int, j: Int): Float {
            val a = bytes[i]
            val b = bytes[j]
            var sum = 0
            for (d in a.indices) sum += a[d] * b[d]
            return sum * scales[i] * scales[j]
        }
    }

    /** Returns the IDs whose list changed (to store) and the IDs whose list went. */
    fun update(lists: MutableMap<Long, Near>, vectors: Vectors): Pair<Set<Long>, Set<Long>> {
        val n = vectors.size
        val index = HashMap<Long, Int>(n * 2)
        vectors.ids.forEachIndexed { i, id -> index[id] = i }
        val gone = lists.keys.filterTo(mutableSetOf()) { it !in index }
        gone.forEach(lists::remove)
        val fresh = BooleanArray(n) { vectors.ids[it] !in lists }
        val changed = mutableSetOf<Long>()
        // Lists that lost a deleted face are made again whole; faces analysed again (fresh, yet
        // still in others' lists at their old vector) only leave, and enter again below.
        val remake = HashSet<Long>()
        if (gone.isNotEmpty() || fresh.any { it }) {
            for ((id, near) in lists.entries) {
                val keep = near.ids.indices.filter { e -> near.ids[e] !in gone && !fresh[index.getValue(near.ids[e])] }
                if (keep.size == near.size) continue
                if (near.ids.any { it in gone }) remake += id
                lists[id] =
                    Near(LongArray(keep.size) { near.ids[keep[it]] }, FloatArray(keep.size) { near.scores[keep[it]] })
                changed += id
            }
        }
        val k = minOf(K, n - 1)
        if (k <= 0) {
            for (i in 0 until n) if (fresh[i]) lists[vectors.ids[i]] = Near(LongArray(0), FloatArray(0))
            return (changed + vectors.ids.filterIndexed { i, _ -> fresh[i] }) to gone
        }
        val ids = arrayOfNulls<LongArray>(n)
        val scores = arrayOfNulls<FloatArray>(n)
        val kept = IntArray(n)
        for (i in 0 until n) {
            if (!fresh[i]) continue
            ids[i] = LongArray(k)
            scores[i] = FloatArray(k)
        }
        for (i in 0 until n) {
            if (!fresh[i]) continue
            val id = vectors.ids[i]
            for (j in 0 until n) {
                // A pair of new faces is compared once, when the first of them is.
                if (j == i || (fresh[j] && j < i)) continue
                val s = vectors.cosine(i, j)
                val other = vectors.ids[j]
                kept[i] = insert(ids[i]!!, scores[i]!!, kept[i], k, other, s)
                if (fresh[j]) {
                    kept[j] = insert(ids[j]!!, scores[j]!!, kept[j], k, id, s)
                } else if (other !in remake) {
                    with(lists.getValue(other), other, id, s)?.let {
                        lists[other] = it
                        changed += other
                    }
                }
            }
        }
        for (i in 0 until n) {
            if (!fresh[i]) continue
            lists[vectors.ids[i]] = Near(ids[i]!!.copyOf(kept[i]), scores[i]!!.copyOf(kept[i]))
            changed += vectors.ids[i]
        }
        for (id in remake) {
            val i = index.getValue(id)
            val near = LongArray(k)
            val s = FloatArray(k)
            var count = 0
            for (j in 0 until n) if (j != i) count = insert(near, s, count, k, vectors.ids[j], vectors.cosine(i, j))
            lists[id] = Near(near.copyOf(count), s.copyOf(count))
        }
        return changed to gone
    }

    /** [near] with face [id] at cosine [s], when it is among the [K] nearest; null when it isn't. */
    private fun with(near: Near, owner: Long, id: Long, s: Float): Near? {
        if (id == owner) return null
        if (near.size == K && !beats(s, id, near.scores[K - 1], near.ids[K - 1])) return null
        val size = minOf(near.size + 1, K)
        val ids = near.ids.copyOf(size)
        val scores = near.scores.copyOf(size)
        insert(ids, scores, minOf(near.size, size), size, id, s)
        return Near(ids, scores)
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

    /** Nearer, or as near with a lower ID. */
    private fun beats(s: Float, id: Long, t: Float, other: Long) = s > t || (s == t && id < other)
}
