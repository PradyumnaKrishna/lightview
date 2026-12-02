// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

import `in`.onpy.lightview.engine.work.Placement
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicReferenceArray
import kotlin.concurrent.thread

/**
 * Kept as faces come and go, so grouping never compares every face with every other. Ties break by the
 * lower face ID, so the same faces give the same lists whatever batches they came in.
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
        val gone = lists.keys.filterTo(mutableSetOf()) { !vectors.has(it) }
        gone.forEach(lists::remove)
        val fresh = BooleanArray(n) { vectors.ids[it] !in lists }
        val changed = mutableSetOf<Long>()
        // Lists that lost a deleted face are made again whole; faces analysed again (fresh, yet
        // still in others' lists at their old vector) only leave, and enter again below. A deleted
        // face may have no list of its own left (its row went with the face), so absence from
        // [vectors] is what marks it, not [gone].
        val remake = BooleanArray(n)
        for ((id, near) in lists.entries) {
            val at = IntArray(near.size) { vectors.ids.binarySearch(near.ids[it]) }
            val keep = near.ids.indices.filter { at[it] >= 0 && !fresh[at[it]] }
            if (keep.size == near.size) continue
            if (at.any { it < 0 }) remake[vectors.indexOf(id)] = true
            lists[id] =
                Near(LongArray(keep.size) { near.ids[keep[it]] }, FloatArray(keep.size) { near.scores[keep[it]] })
            changed += id
        }
        val k = minOf(K, n - 1)
        if (k <= 0) {
            for (i in 0 until n) if (fresh[i]) lists[vectors.ids[i]] = Near(LongArray(0), FloatArray(0))
            return (changed + vectors.ids.filterIndexed { i, _ -> fresh[i] }) to gone
        }
        val rows = (0 until n).filter { fresh[it] || remake[it] }.toIntArray()
        val pass = Pass(vectors, fresh, remake, lists, rows, k)
        pass.run()
        for (r in rows.indices) {
            val id = vectors.ids[rows[r]]
            lists[id] = Near(pass.ids[r].copyOf(pass.kept[r]), pass.scores[r].copyOf(pass.kept[r]))
            changed += id
        }
        for (j in 0 until n) {
            val near = pass.entered(j) ?: continue
            lists[vectors.ids[j]] = near
            changed += vectors.ids[j]
        }
        return changed to gone
    }

    /**
     * Rows go a block at a time to one thread per core, compared with every face while the block stays in
     * cache; a background job's cpuset allows fewer cores, so they are counted at each update.
     *
     * Scales multiply in a fixed order, as float products depend on it: both lists of a fresh pair hold
     * the same cosine.
     */
    private class Pass(
        private val vectors: Vectors,
        private val fresh: BooleanArray,
        remake: BooleanArray,
        private val lists: Map<Long, Near>,
        private val rows: IntArray,
        private val k: Int,
    ) {
        val ids = Array(rows.size) { LongArray(k) }
        val scores = Array(rows.size) { FloatArray(k) }
        val kept = IntArray(rows.size)

        private val n = vectors.size

        // The kept lists fresh faces may enter, and each one's last entry when full, so most pairs
        // are dropped where they are found. The rest enter a shared copy of the list, from any
        // thread in any order: a top-K list doesn't depend on the order its entries came in.
        private val open = BooleanArray(n) { !fresh[it] && !remake[it] }
        private val full = BooleanArray(n)
        private val lastId = LongArray(n)
        private val lastScore = FloatArray(n)

        init {
            for (j in 0 until n) {
                if (!open[j]) continue
                val near = lists.getValue(vectors.ids[j])
                if (near.size < K) continue
                full[j] = true
                lastId[j] = near.ids[K - 1]
                lastScore[j] = near.scores[K - 1]
            }
        }

        private val blocks = (rows.size + BLOCK - 1) / BLOCK
        private val threads = minOf(Placement.threads(Runtime.getRuntime().availableProcessors()), blocks)
        private val entering = AtomicReferenceArray<Entering>(n)

        fun run() {
            val next = AtomicInteger()
            val failure = AtomicReference<Throwable>()

            fun work() {
                try {
                    while (failure.get() == null) {
                        val b = next.getAndIncrement()
                        if (b >= blocks) break
                        block(b)
                    }
                } catch (e: Throwable) {
                    failure.compareAndSet(null, e)
                }
            }
            // Helpers inherit the caller's cpuset, but on ART they run at Java's default priority
            // (nice 0), not the caller's.
            val helpers = ArrayList<Thread>()
            try {
                for (t in 1 until threads) helpers += thread(name = "face-graph-$t") { work() }
                work()
            } catch (e: Throwable) {
                failure.compareAndSet(null, e)
            } finally {
                helpers.forEach(Thread::join)
            }
            failure.get()?.let { throw it }
        }

        private fun block(b: Int) {
            val from = b * BLOCK
            val to = minOf(from + BLOCK, rows.size)
            val own = Array(to - from) { vectors.bytes[rows[from + it]] }
            val faceIds = vectors.ids
            val scales = vectors.scales
            val foundIds = LongArray(BLOCK)
            val foundScores = FloatArray(BLOCK)
            for (j in 0 until n) {
                var found = 0
                val col = vectors.bytes[j]
                val other = faceIds[j]
                for (r in from until to) {
                    val i = rows[r]
                    if (i == j) continue
                    val dot = dot(own[r - from], col)
                    val swap = fresh[i] && fresh[j] && j < i
                    val s = dot * scales[if (swap) j else i] * scales[if (swap) i else j]
                    kept[r] = insert(ids[r], scores[r], kept[r], k, other, s)
                    if (fresh[i] && open[j] &&
                        (!full[j] || beats(s, faceIds[i], lastScore[j], lastId[j]))
                    ) {
                        foundIds[found] = faceIds[i]
                        foundScores[found++] = s
                    }
                }
                if (found > 0) enter(j, foundIds, foundScores, found)
            }
        }

        private fun enter(j: Int, ids: LongArray, scores: FloatArray, count: Int) {
            val list =
                entering.get(j) ?: run {
                    entering.compareAndSet(j, null, Entering(lists.getValue(vectors.ids[j])))
                    entering.get(j)
                }
            synchronized(list) {
                for (e in 0 until count) list.size = insert(list.ids, list.scores, list.size, K, ids[e], scores[e])
            }
        }

        fun entered(j: Int): Near? = entering.get(j)?.let { Near(it.ids.copyOf(it.size), it.scores.copyOf(it.size)) }
    }

    private class Entering(near: Near) {
        val ids = near.ids.copyOf(K)
        val scores = near.scores.copyOf(K)
        var size = near.size
    }

    private fun dot(a: ByteArray, b: ByteArray): Int {
        var sum = 0
        for (d in a.indices) sum += a[d] * b[d]
        return sum
    }

    /** Rows per block: their vectors (512 bytes each) stay in cache while every face passes them. */
    private const val BLOCK = 8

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
