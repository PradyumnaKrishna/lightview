// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

import java.nio.ByteBuffer

/**
 * Each face's [K] nearest other faces by cosine, kept as faces come and go, so grouping
 * ([FaceGroups]) never compares every face with every other: adding a batch's faces costs
 * one pass over the library per new face, and removing faces only drops them from lists.
 *
 * Lists are exact for the faces present when each list was last touched: a face added later
 * enters every list it beats. A removed face leaves a list one entry short until a later face
 * fills it, which only makes grouping a little stricter there. A face whose vector changed
 * (analysed again, keeping its ID) has its list dropped by the store, and is taken out of
 * every list and added again.
 *
 * Ties break by the lower face ID. Faces added alone give the same lists in any batches; after
 * removals, a list may stay short of what a fresh pass would give, so two phones whose faces
 * came and went differently can group a little differently. The user's choices, which are
 * what syncs, hold either way.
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
        val index = HashMap<Long, Int>(vectors.size * 2)
        vectors.ids.forEachIndexed { i, id -> index[id] = i }
        val gone = lists.keys.filterTo(mutableSetOf()) { it !in index }
        gone.forEach(lists::remove)
        val added = vectors.ids.filter { it !in lists }.toSet()
        // A face without a list may still sit in others' lists, at its old vector's cosine (it was
        // analysed again, keeping its ID): it leaves them, and enters again as a new face.
        val stale = gone + added
        val changed = mutableSetOf<Long>()
        if (stale.isNotEmpty()) {
            for ((id, near) in lists.entries) {
                if (near.ids.none { it in stale }) continue
                val keep = near.ids.indices.filter { near.ids[it] !in stale }
                lists[id] =
                    Near(LongArray(keep.size) { near.ids[keep[it]] }, FloatArray(keep.size) { near.scores[keep[it]] })
                changed += id
            }
        }
        val k = minOf(K, vectors.size - 1)
        if (k <= 0) {
            added.forEach { lists[it] = Near(LongArray(0), FloatArray(0)) }
            return (changed + added) to gone
        }
        for (id in added) {
            val i = index.getValue(id)
            val ids = LongArray(k)
            val scores = FloatArray(k)
            var kept = 0
            for (j in 0 until vectors.size) {
                if (j == i) continue
                val s = vectors.cosine(i, j)
                val other = vectors.ids[j]
                kept = insert(ids, scores, kept, k, other, s)
                // An older face whose list this one beats takes it in; new faces get full lists.
                if (other !in added) {
                    val near = lists.getValue(other)
                    val grown = with(near, other, id, s)
                    if (grown != null) {
                        lists[other] = grown
                        changed += other
                    }
                }
            }
            lists[id] = Near(ids.copyOf(kept), scores.copyOf(kept))
            changed += id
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
