// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

import `in`.onpy.lightview.engine.ml.People.Face

/** Written as [id] only at the mirror and the API. */
internal sealed interface Who {
    val id: String

    data class Person(override val id: String) : Who

    data class Group(val group: Long) : Who {
        override val id: String get() = PREFIX + group
    }

    companion object {
        private const val PREFIX = "group:"

        /** Null for a malformed group ID. */
        fun of(id: String): Who? {
            if (!id.startsWith(PREFIX)) return Person(id)
            return id
                .removePrefix(PREFIX)
                .toLongOrNull()
                ?.let(::Group)
                ?.takeIf { it.id == id }
        }
    }
}

internal enum class How(val dbValue: String) { Confirmed("confirmed"), Grouped("grouped") }

/** Where a face ended up: [who] it is and [how], and its group and tight group. */
internal class Placed(val face: Face, val who: Who?, val how: How?, val group: Long?, val tight: Long?)

/**
 * The [k] nearest faces someone owns vote, [min] of them must be the person's, and [fair] raises [floor]
 * for a fair face.
 */
data class Vote(val k: Int, val min: Int, val floor: Float, val fair: Float)

/**
 * 1. Confirmed faces are their person's, rejected ones never.
 * 2. A group holding a person's confirmed faces is theirs.
 * 3. A lone face whose nearest faces are mostly one person's joins them by [Vote]: a gap is better than a
 *    wrong name.
 * 4. One face per person per photo unless confirmed.
 *
 * A face never goes to someone when a face rejected for them is nearer than those it would join by.
 */
internal fun persons(
    decisions: Decisions,
    grouping: FaceGroups.Grouping,
    lists: Map<Long, FaceGraph.Near>,
    profile: FaceProfile,
): Map<Long, Pair<Who, How>> {
    val faces = decisions.faces
    val confirmed = decisions.confirmed
    val rejected = decisions.rejected
    val placed = HashMap<Long, Pair<Who, How>>()
    confirmed.forEach { (face, p) -> placed[face] = Who.Person(p) to How.Confirmed }

    fun nearerRejected(f: Face, p: String, nearest: Float): Boolean {
        val against = decisions.rejectedFor[p] ?: return false
        val near = lists[f.id] ?: return false
        return (0 until near.size).any { near.ids[it] in against && near.scores[it] > nearest }
    }

    val members = sortedMapOf<Long, MutableList<Face>>()
    for (f in faces) grouping.placed[f.id]?.let { members.getOrPut(it.group) { mutableListOf() } += f }
    for ((gid, inside) in members) {
        val named = inside.mapNotNullTo(HashSet()) { confirmed[it.id] }
        check(named.size <= 1) { "Group $gid holds faces confirmed for ${named.size} people" }
        val p = named.firstOrNull()
        val rest = inside.filter { it.id !in confirmed }
        if (p == null) {
            rest.forEach { placed[it.id] = Who.Group(gid) to How.Grouped }
            continue
        }
        val group = inside.mapTo(HashSet()) { it.id }
        for (f in rest) {
            if (p in rejected[f.id].orEmpty()) continue
            if (nearerRejected(f, p, nearestIn(lists[f.id], group))) continue
            placed[f.id] = Who.Person(p) to How.Grouped
        }
    }

    // Votes count only neighbours at the floor or nearer (the lists run nearest first), and only
    // the faces placed above: one vote never brings another.
    val vote = profile.vote
    val at = HashMap<Long, Face>(faces.size * 2).apply { faces.forEach { put(it.id, it) } }
    val voted = HashMap<Long, String>()
    for (f in faces) {
        if (f.tier == FaceQuality.Tier.Poor || f.id in confirmed) continue
        val current = placed[f.id]?.first
        if (current is Who.Person) continue
        // Only faces alone in their group: a group of several is the user's to accept.
        if (current != null && members.getValue(grouping.placed.getValue(f.id).group).size > 1) continue
        val near = lists[f.id] ?: continue
        val floor = vote.floor + if (f.tier == FaceQuality.Tier.Fair) vote.fair else 0f
        val votes = mutableListOf<Pair<String, Float>>()
        for (e in 0 until near.size) {
            if (votes.size == vote.k || near.scores[e] < floor) break
            val other = near.ids[e]
            if (other !in at) continue
            val p = (placed[other]?.first as? Who.Person)?.id ?: continue
            votes += p to near.scores[e]
        }
        val counts = votes.groupingBy { it.first }.eachCount()
        val winner =
            counts.entries
                .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
                .firstOrNull() ?: continue
        val p = winner.key
        if (winner.value < vote.min || counts.values.count { it == winner.value } > 1) continue
        val nearest = votes.first { it.first == p }.second
        val other = votes.firstOrNull { it.first != p }?.second
        if (other != null && nearest - other < profile.lead) continue
        if (p in rejected[f.id].orEmpty() || nearerRejected(f, p, nearest)) continue
        voted[f.id] = p
    }
    voted.forEach { (face, p) -> placed[face] = Who.Person(p) to How.Grouped }

    for ((_, inPhoto) in faces.groupBy { it.content }) {
        val byWho = inPhoto.filter { placed[it.id]?.second == How.Grouped }.groupBy { placed.getValue(it.id).first }
        for ((who, theirs) in byWho) {
            val sure = who is Who.Person && inPhoto.any { confirmed[it.id] == who.id }
            val stay = if (sure) null else theirs.maxWith(compareBy<Face> { it.clarity }.thenByDescending { it.id })
            theirs.filter { it !== stay }.forEach { placed.remove(it.id) }
        }
    }
    return placed
}

private fun nearestIn(near: FaceGraph.Near?, ids: Set<Long>): Float {
    if (near == null) return -1f
    for (e in 0 until near.size) if (near.ids[e] in ids) return near.scores[e]
    return -1f
}
