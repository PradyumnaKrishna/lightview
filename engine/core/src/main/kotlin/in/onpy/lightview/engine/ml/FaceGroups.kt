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

    /** The thresholds, measured per model pack on public faces. */
    data class Rules(
        val link: Float,
        val shared: Int,
        val join: Float,
        val width: Float,
        val widthShare: Float,
        val fairMargin: Float,
        val fairLead: Float,
    ) {
        companion object {
            /**
             * For InsightFace's MobileFaceNet (`w600k_mbf`). No setting grouped two unrelated
             * people; join decides how often look-alike relatives share a group (twins in 10 of 49
             * test libraries here, none from join 0.63), the user's choice of a middle way.
             */
            val MOBILEFACENET =
                Rules(
                    link = 0.55f,
                    shared = 4,
                    join = 0.50f,
                    width = 0.35f,
                    widthShare = 0.95f,
                    fairMargin = 0.05f,
                    fairLead = 0.05f,
                )
        }
    }

    /**
     * Groups [faces] (no two with one ID) over their neighbour [lists], with their [vectors]
     * (all of them, unit length), under [rules]. [previous] is the last grouping's group by
     * face ID, and [nextId] the first group ID it never used.
     */
    fun group(
        faces: List<Face>,
        lists: Map<Long, FaceGraph.Near>,
        vectors: FaceGraph.Vectors,
        rules: Rules = Rules.MOBILEFACENET,
        previous: Map<Long, Long> = emptyMap(),
        nextId: Long = 1,
    ): Grouping {
        val sorted = faces.sortedBy { it.id }
        val at = HashMap<Long, Int>(sorted.size * 2).apply { sorted.forEachIndexed { i, f -> put(f.id, i) } }
        val n = sorted.size
        val vec = IntArray(n) { vectors.indexOf(sorted[it].id) }
        val good = BooleanArray(n) { sorted[it].tier == FaceQuality.Tier.Good }

        // 1–2. Strict links, and the tight groups they make: strongest first, each joining two
        // groups only when they are alike on average too, so one face can't tie two people.
        val tight = UnionFind(sorted, vectors, vec, rules.join)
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
        links.forEach { tight.union(it.a, it.b) }

        // 3. Joining tight groups by average linkage.
        val clusters = Clusters(sorted, vectors, vec)
        for (i in 0 until n) if (good[i]) clusters.add(tight.find(i), i)
        clusters.join(rules.join, lists, at, good, tight)

        // 4. Width check: a joined group too wide falls back to its tight groups.
        val members = HashMap<Int, MutableList<Int>>()
        for (i in 0 until n) if (good[i]) members.getOrPut(clusters.rootOf(tight.find(i))) { mutableListOf() } += i
        val group = IntArray(n) { -1 }
        for ((root, inside) in members) {
            val tights = inside.map { tight.find(it) }.toSet()
            val wide = tights.size > 1 && clusters.width(inside, rules.widthShare) > rules.width
            for (i in inside) group[i] = if (wide) tight.find(i) else root
        }

        // 5. Fair faces join the neighbouring group they are closest to, well ahead of the next;
        // the group's centre is its good faces', so which fair faces join doesn't depend on order.
        val sums = HashMap<Int, FloatArray>()
        val sizes = HashMap<Int, Int>()
        val photos = HashMap<Int, MutableSet<String>>()
        val owners = HashMap<Int, Owners>()
        for (i in 0 until n) {
            if (group[i] < 0) continue
            vectors.addTo(sums.getOrPut(group[i]) { FloatArray(vectors.dimension) }, vec[i])
            sizes.merge(group[i], 1, Int::plus)
            photos.getOrPut(group[i]) { mutableSetOf() } += sorted[i].photo
            owners.getOrPut(group[i]) { Owners() }.add(sorted[i])
        }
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
                    .map { g -> g to vectors.dot(vec[i], sums.getValue(g)) / sizes.getValue(g) }
                    .sortedWith(compareByDescending<Pair<Int, Float>> { it.second }.thenBy { it.first })
            val best = candidates.firstOrNull() ?: continue
            val lead = best.second - (candidates.getOrNull(1)?.second ?: -1f)
            if (best.second >= rules.link + rules.fairMargin && lead >= rules.fairLead) {
                fits += Fit(i, best.first, best.second)
            }
        }
        fits.sortWith(compareByDescending<Fit> { it.score }.thenBy { it.face })
        for (fit in fits) {
            val face = sorted[fit.face]
            val own = Owners().apply { add(face) }
            val theirs = owners.getValue(fit.group)
            if (face.photo in photos.getValue(fit.group) || own.clashes(theirs)) continue
            group[fit.face] = fit.group
            photos.getValue(fit.group) += face.photo
            theirs.addAll(own)
        }

        // 6. Stable IDs.
        val byGroup = sortedMapOf<Int, MutableList<Int>>()
        for (i in 0 until n) if (group[i] >= 0) byGroup.getOrPut(group[i]) { mutableListOf() } += i
        val oldSizes = previous.values.groupingBy { it }.eachCount()
        val overlaps = mutableListOf<Triple<Int, Long, Int>>()
        for ((g, inside) in byGroup) {
            inside
                .mapNotNull { previous[sorted[it].id] }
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
        var next = maxOf(nextId, (previous.values.maxOrNull() ?: 0) + 1)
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
     * Union–find over [faces]' indices, the lowest index as each set's root, so roots don't
     * depend on order. A union is refused when it would cross a cannot-link (two faces of one
     * photo, or [Owners.clashes]), or when the two sets' average linkage is under [floor].
     */
    private class UnionFind(
        private val faces: List<Face>,
        private val vectors: FaceGraph.Vectors,
        private val vec: IntArray,
        private val floor: Float,
    ) {
        private val parent = IntArray(faces.size) { it }
        private val photos = HashMap<Int, MutableSet<String>>()
        private val owners = HashMap<Int, Owners>()
        private val sums = HashMap<Int, FloatArray>()
        private val sizes = HashMap<Int, Int>()

        private fun sumOf(r: Int) =
            sums.getOrPut(r) { FloatArray(vectors.dimension).also { vectors.addTo(it, vec[r]) } }

        private fun photosOf(r: Int) = photos.getOrPut(r) { mutableSetOf(faces[r].photo) }

        private fun ownersOf(r: Int) = owners.getOrPut(r) { Owners().apply { add(faces[r]) } }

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

        fun union(a: Int, b: Int) {
            val ra = find(a)
            val rb = find(b)
            if (ra == rb) return
            val oa = ownersOf(ra)
            val ob = ownersOf(rb)
            if (oa.clashes(ob)) return
            val sa = photosOf(ra)
            val sb = photosOf(rb)
            if (sa.size <= sb.size) {
                if (sa.any { it in sb }) return
            } else if (sb.any { it in sa }) {
                return
            }
            val suma = sumOf(ra)
            val sumb = sumOf(rb)
            val na = sizes[ra] ?: 1
            val nb = sizes[rb] ?: 1
            var dot = 0f
            for (d in suma.indices) dot += suma[d] * sumb[d]
            if (dot / (na.toFloat() * nb) < floor) return
            val (keep, gone) = if (ra < rb) ra to rb else rb to ra
            parent[gone] = keep
            val (small, large) = if (sa.size <= sb.size) sa to sb else sb to sa
            large += small
            photos[keep] = large
            photos.remove(gone)
            oa.addAll(ob)
            owners[keep] = oa
            owners.remove(gone)
            for (d in suma.indices) suma[d] += sumb[d]
            sums[keep] = suma
            sums.remove(gone)
            sizes[keep] = na + nb
            sizes.remove(gone)
        }
    }

    /**
     * Tight groups being joined: each keeps the sum of its vectors, its size, its photos and
     * its [Owners]; average linkage is `sum_a · sum_b / (|a| |b|)`.
     */
    private class Clusters(
        private val faces: List<Face>,
        private val vectors: FaceGraph.Vectors,
        private val vec: IntArray,
    ) {
        private val parent = HashMap<Int, Int>()
        private val sum = HashMap<Int, FloatArray>()
        private val size = HashMap<Int, Int>()
        private val photos = HashMap<Int, MutableSet<String>>()
        private val owners = HashMap<Int, Owners>()
        private val version = HashMap<Int, Int>()

        fun add(root: Int, i: Int) {
            parent.putIfAbsent(root, root)
            vectors.addTo(sum.getOrPut(root) { FloatArray(vectors.dimension) }, vec[i])
            size.merge(root, 1, Int::plus)
            photos.getOrPut(root) { mutableSetOf() } += faces[i].photo
            owners.getOrPut(root) { Owners() }.add(faces[i])
        }

        fun rootOf(c: Int): Int {
            var r = c
            while (parent.getValue(r) != r) r = parent.getValue(r)
            return r
        }

        private fun linkage(a: Int, b: Int): Float {
            val sa = sum.getValue(a)
            val sb = sum.getValue(b)
            var s = 0f
            for (d in sa.indices) s += sa[d] * sb[d]
            return s / (size.getValue(a).toFloat() * size.getValue(b))
        }

        private fun compatible(a: Int, b: Int): Boolean {
            val pa = photos.getValue(a)
            val pb = photos.getValue(b)
            val (small, large) = if (pa.size <= pb.size) pa to pb else pb to pa
            if (small.any { it in large }) return false
            return !owners.getValue(a).clashes(owners.getValue(b))
        }

        /** A candidate join of [a] and [b] (roots, a < b) at [score], valid while both are at [va] and [vb]. */
        private class Candidate(val a: Int, val b: Int, val score: Float, val va: Int, val vb: Int)

        fun join(
            threshold: Float,
            lists: Map<Long, FaceGraph.Near>,
            at: Map<Long, Int>,
            good: BooleanArray,
            tight: UnionFind,
        ) {
            val neighbours = HashMap<Int, MutableSet<Int>>()
            for (i in faces.indices) {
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
                val score = linkage(x, y)
                if (score >= threshold) queue += Candidate(x, y, score, version[x] ?: 0, version[y] ?: 0)
            }
            for ((a, others) in neighbours) for (b in others) if (a < b) offer(a, b)
            while (queue.isNotEmpty()) {
                val p = queue.poll()
                if (parent.getValue(p.a) != p.a || parent.getValue(p.b) != p.b) continue
                if ((version[p.a] ?: 0) != p.va || (version[p.b] ?: 0) != p.vb) continue
                if (!compatible(p.a, p.b)) continue
                // The lower root takes the higher in.
                val (keep, gone) = p.a to p.b
                parent[gone] = keep
                val sk = sum.getValue(keep)
                val sg = sum.getValue(gone)
                for (d in sk.indices) sk[d] += sg[d]
                size[keep] = size.getValue(keep) + size.getValue(gone)
                photos.getValue(keep) += photos.getValue(gone)
                owners.getValue(keep).addAll(owners.getValue(gone))
                version[keep] = (version[keep] ?: 0) + 1
                val around = (neighbours[keep].orEmpty() + neighbours[gone].orEmpty()).map(::rootOf).toSortedSet()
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

        /** The [share] quantile of 1 − cosine to the centre of faces [inside]. */
        fun width(inside: List<Int>, share: Float): Float {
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
}
