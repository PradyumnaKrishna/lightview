// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

import java.util.PriorityQueue

/**
 * Groups faces that are one person, strictly: a group holding two people costs the user a split, two
 * groups of one person only a "Same person?" tap.
 *
 * Strict links between good faces form tight groups, which join by average linkage unless a cannot-link
 * (two faces of one photo, or the user's choices) stands; a joined group too wide falls back to its tight
 * groups. Fair faces join only a clear best group and never link groups; poor faces are never grouped. A
 * group keeps an earlier ID when it holds more than half of that group's faces.
 *
 * The same faces, lists and choices give the same groups: everything goes in face ID order, ties break by
 * ID, and every pass starts from scratch (linear in faces × [FaceGraph.K]).
 */
object FaceGroups {
    /**
     * A face to group: its ID in `derived.db`, its photo, its tier, the person the user
     * confirmed it as, if any, and the people the user said it is not.
     */
    class Face(
        val id: Long,
        val photo: String,
        val tier: FaceQuality.Tier,
        val person: String? = null,
        val rejected: Set<String> = emptySet(),
    )

    private class Owners(val persons: MutableSet<String> = HashSet(), val refused: MutableSet<String> = HashSet()) {
        fun add(face: Face) {
            face.person?.let { persons += it }
            refused += face.rejected
        }

        fun addAll(other: Owners) {
            persons += other.persons
            refused += other.refused
        }

        fun clashes(other: Owners): Boolean =
            (persons + other.persons).size > 1 || persons.any { it in other.refused } ||
                other.persons.any { it in refused }
    }

    /** Where grouping put a face: its [group] (a stable ID) and its [tight] group within it (the lowest face ID there). */
    data class Placed(val group: Long, val tight: Long)

    /** What a pass gave: each grouped face's place, and the next unused group ID. */
    data class Grouping(val placed: Map<Long, Placed>, val nextId: Long)

    data class Rules(
        val link: Float,
        val shared: Int,
        val join: Float,
        val width: Float,
        val widthShare: Float,
        val fairMargin: Float,
        val fairLead: Float,
    )

    fun group(
        faces: List<Face>,
        lists: Map<Long, FaceGraph.Near>,
        vectors: FaceGraph.Vectors,
        profile: FaceProfile,
        previous: Grouping,
    ): Grouping {
        val rules = profile.rules
        val before = previous.placed.mapValues { it.value.group }
        val sorted = faces.sortedBy { it.id }
        val at = HashMap<Long, Int>(sorted.size * 2).apply { sorted.forEachIndexed { i, f -> put(f.id, i) } }
        val n = sorted.size
        val vec = IntArray(n) { vectors.indexOf(sorted[it].id) }
        val good = BooleanArray(n) { sorted[it].tier == FaceQuality.Tier.Good }

        // 1–2. Strict links, strongest first; each join also needs average likeness, so one face can't
        // tie two people.
        val tight = Sets(sorted, vectors, vec)
        val nearSets = arrayOfNulls<HashSet<Long>>(n)

        fun nearSet(i: Int): HashSet<Long> =
            nearSets[i] ?: (lists[sorted[i].id]?.ids?.toHashSet() ?: HashSet()).also { nearSets[i] = it }
        val links = mutableListOf<Link>()
        for (i in 0 until n) {
            if (!good[i]) continue
            val near = lists[sorted[i].id] ?: continue
            for (e in 0 until near.size) {
                if (near.scores[e] < rules.link) break
                val j = at[near.ids[e]] ?: continue
                if (j <= i || !good[j] || sorted[i].photo == sorted[j].photo) continue
                if (sorted[i].id !in nearSet(j)) continue
                if (shared(nearSet(i), lists[sorted[j].id]) < rules.shared) continue
                links += Link(i, j, near.scores[e])
            }
        }
        links.sortWith(compareByDescending<Link> { it.score }.thenBy { it.a }.thenBy { it.b })
        for (link in links) {
            val a = tight.find(link.a)
            val b = tight.find(link.b)
            if (a != b && tight.compatible(a, b) && tight.linkage(a, b) >= rules.join) tight.join(a, b)
        }

        // 3. Joining tight groups by average linkage. Their sums are made again in face order,
        // not taken from the links' merge order, so a join doesn't hang on rounding.
        val clusters = Sets(sorted, vectors, vec)
        for (i in 0 until n) if (good[i] && tight.find(i) != i) clusters.add(i, tight.find(i))
        join(clusters, sorted, rules.join, lists, at, good, tight)

        // 4. Width check: a joined group too wide falls back to its tight groups.
        val members = HashMap<Int, MutableList<Int>>()
        for (i in 0 until n) if (good[i]) members.getOrPut(clusters.find(i)) { mutableListOf() } += i
        val group = IntArray(n) { -1 }
        for ((root, inside) in members) {
            val tights = inside.map { tight.find(it) }.toSet()
            val wide = tights.size > 1 && width(inside, vectors, vec, rules.widthShare) > rules.width
            for (i in inside) group[i] = if (wide) tight.find(i) else root
        }

        // 5. Fair faces join the neighbouring group they are closest to, well ahead of the next;
        // fits are all scored before any joins, against the good faces' centres, so which fair
        // faces join doesn't depend on order.
        val groups = Sets(sorted, vectors, vec)
        for (i in 0 until n) if (group[i] >= 0 && group[i] != i) groups.add(i, group[i])
        val fits = mutableListOf<Fit>()
        for (i in 0 until n) {
            if (sorted[i].tier != FaceQuality.Tier.Fair) continue
            val near = lists[sorted[i].id] ?: continue
            val candidates =
                near.ids
                    .toList()
                    .mapNotNull { at[it] }
                    .filter { group[it] >= 0 }
                    .map { group[it] }
                    .distinct()
                    .map { g -> g to groups.likeness(i, g) }
                    .sortedWith(compareByDescending<Pair<Int, Float>> { it.second }.thenBy { it.first })
            val best = candidates.firstOrNull() ?: continue
            val lead = best.second - (candidates.getOrNull(1)?.second ?: -1f)
            if (best.second >= rules.link + rules.fairMargin && lead >= rules.fairLead) {
                fits += Fit(i, best.first, best.second)
            }
        }
        fits.sortWith(compareByDescending<Fit> { it.score }.thenBy { it.face })
        for (fit in fits) {
            if (!groups.compatible(fit.group, fit.face)) continue
            group[fit.face] = fit.group
            groups.add(fit.face, fit.group)
        }

        // 6. Stable IDs.
        val byGroup = sortedMapOf<Int, MutableList<Int>>()
        for (i in 0 until n) if (group[i] >= 0) byGroup.getOrPut(group[i]) { mutableListOf() } += i
        val oldSizes = before.values.groupingBy { it }.eachCount()
        val overlaps = mutableListOf<Triple<Int, Long, Int>>()
        for ((g, inside) in byGroup) {
            inside
                .mapNotNull { before[sorted[it].id] }
                .groupingBy { it }
                .eachCount()
                .filter { (old, count) -> count * 2 > oldSizes.getValue(old) }
                .forEach { (old, count) -> overlaps += Triple(g, old, count) }
        }
        val ids = HashMap<Int, Long>()
        val taken = HashSet<Long>()
        for ((g, old, _) in overlaps.sortedWith(
            compareByDescending<Triple<Int, Long, Int>> {
                it.third
            }.thenBy { it.first }.thenBy { it.second },
        )) {
            if (g in ids || old in taken) continue
            ids[g] = old
            taken += old
        }
        var next = maxOf(previous.nextId, (before.values.maxOrNull() ?: 0) + 1)
        for (g in byGroup.keys) if (g !in ids) ids[g] = next++
        val placed = HashMap<Long, Placed>()
        for ((g, inside) in byGroup) {
            for (i in inside) {
                val t = if (good[i]) sorted[tight.find(i)].id else sorted[i].id
                placed[sorted[i].id] = Placed(ids.getValue(g), t)
            }
        }
        return Grouping(placed, next)
    }

    private fun shared(a: Set<Long>, b: FaceGraph.Near?): Int = b?.ids?.count { it in a } ?: 0

    private class Link(val a: Int, val b: Int, val score: Float)

    private class Fit(val face: Int, val group: Int, val score: Float)

    /**
     * A set's root is its lowest index, so roots don't depend on order. Average linkage
     * is `sum_a · sum_b / (|a| |b|)`.
     */
    private class Sets(
        private val faces: List<Face>,
        private val vectors: FaceGraph.Vectors,
        private val vec: IntArray,
    ) {
        private val parent = IntArray(faces.size) { it }
        private val sums = HashMap<Int, FloatArray>()
        private val sizes = HashMap<Int, Int>()
        private val photos = HashMap<Int, MutableSet<String>>()
        private val owners = HashMap<Int, Owners>()

        private fun sum(r: Int) = sums.getOrPut(r) { FloatArray(vectors.dimension).also { vectors.addTo(it, vec[r]) } }

        private fun size(r: Int) = sizes[r] ?: 1

        private fun photos(r: Int) = photos.getOrPut(r) { mutableSetOf(faces[r].photo) }

        private fun owners(r: Int) = owners.getOrPut(r) { Owners().apply { add(faces[r]) } }

        fun find(i: Int): Int {
            var r = i
            while (parent[r] != r) r = parent[r]
            var x = i
            while (parent[x] != r) {
                val up = parent[x]
                parent[x] = r
                x = up
            }
            return r
        }

        fun isRoot(r: Int) = parent[r] == r

        fun add(i: Int, root: Int) {
            parent[i] = root
            vectors.addTo(sum(root), vec[i])
            sizes[root] = size(root) + 1
            photos(root) += faces[i].photo
            owners(root).add(faces[i])
        }

        fun compatible(a: Int, b: Int): Boolean {
            val pa = photos(a)
            val pb = photos(b)
            val (small, large) = if (pa.size <= pb.size) pa to pb else pb to pa
            return small.none { it in large } && !owners(a).clashes(owners(b))
        }

        fun linkage(a: Int, b: Int): Float {
            val sa = sum(a)
            val sb = sum(b)
            var s = 0f
            for (d in sa.indices) s += sa[d] * sb[d]
            return s / (size(a).toFloat() * size(b))
        }

        fun likeness(i: Int, root: Int): Float = vectors.dot(vec[i], sum(root)) / size(root)

        fun join(a: Int, b: Int) {
            val (keep, gone) = if (a < b) a to b else b to a
            val sk = sum(keep)
            val sg = sum(gone)
            for (d in sk.indices) sk[d] += sg[d]
            sizes[keep] = size(keep) + size(gone)
            val pk = photos(keep)
            val pg = photos(gone)
            photos[keep] = if (pk.size >= pg.size) pk.apply { addAll(pg) } else pg.apply { addAll(pk) }
            owners(keep).addAll(owners(gone))
            parent[gone] = keep
            sums.remove(gone)
            sizes.remove(gone)
            photos.remove(gone)
            owners.remove(gone)
        }
    }

    /** Stale once either root changed since [va] / [vb]. */
    private class Candidate(val a: Int, val b: Int, val score: Float, val va: Int, val vb: Int)

    /** Joins [sets] (tight groups) by average linkage, the closest pair first, among groups whose faces are neighbours. */
    private fun join(
        sets: Sets,
        faces: List<Face>,
        threshold: Float,
        lists: Map<Long, FaceGraph.Near>,
        at: Map<Long, Int>,
        good: BooleanArray,
        tight: Sets,
    ) {
        val version = HashMap<Int, Int>()
        val neighbours = HashMap<Int, MutableSet<Int>>()
        for (i in good.indices) {
            if (!good[i]) continue
            val a = tight.find(i)
            val near = lists[faces[i].id] ?: continue
            for (id in near.ids) {
                val j = at[id] ?: continue
                if (!good[j]) continue
                val b = tight.find(j)
                if (a == b) continue
                neighbours.getOrPut(a) { sortedSetOf() } += b
                neighbours.getOrPut(b) { sortedSetOf() } += a
            }
        }
        val queue =
            PriorityQueue<Candidate>(
                compareByDescending<Candidate> { it.score }.thenBy { it.a }.thenBy { it.b },
            )

        fun offer(a: Int, b: Int) {
            val (x, y) = if (a < b) a to b else b to a
            val score = sets.linkage(x, y)
            if (score >= threshold) queue += Candidate(x, y, score, version[x] ?: 0, version[y] ?: 0)
        }
        for ((a, others) in neighbours) for (b in others) if (a < b) offer(a, b)
        while (queue.isNotEmpty()) {
            val p = queue.poll()
            if (!sets.isRoot(p.a) || !sets.isRoot(p.b)) continue
            if ((version[p.a] ?: 0) != p.va || (version[p.b] ?: 0) != p.vb) continue
            if (!sets.compatible(p.a, p.b)) continue
            sets.join(p.a, p.b)
            val (keep, gone) = p.a to p.b
            version[keep] = (version[keep] ?: 0) + 1
            val around = (neighbours[keep].orEmpty() + neighbours[gone].orEmpty()).map(sets::find).toSortedSet()
            around -= keep
            neighbours[keep] = around
            for (other in around) {
                neighbours.getOrPut(other) { sortedSetOf() }.apply {
                    remove(gone)
                    add(keep)
                }
                offer(keep, other)
            }
        }
    }

    private fun width(inside: List<Int>, vectors: FaceGraph.Vectors, vec: IntArray, share: Float): Float {
        val centre = FloatArray(vectors.dimension)
        inside.forEach { vectors.addTo(centre, vec[it]) }
        var norm = 0f
        for (x in centre) norm += x * x
        norm = kotlin.math.sqrt(norm)
        if (norm == 0f) return 2f
        val distances = inside.map { 1 - vectors.dot(vec[it], centre) / norm }.sorted()
        return distances[((distances.size - 1) * share).toInt()]
    }
}
