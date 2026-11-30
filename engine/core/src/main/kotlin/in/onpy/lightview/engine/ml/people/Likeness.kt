// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

import `in`.onpy.lightview.engine.ml.People.State
import `in`.onpy.lightview.engine.ml.People.Suggestion
import `in`.onpy.lightview.engine.user.FaceKey

private const val SUGGESTIONS = 20

private const val CANDIDATES = 5

private const val PER_YEAR = 8

private const val NEAREST = 3

private const val SAMPLE = 20

private const val SHORTLIST = 60

private const val REFUSED = 3

private const val YEAR = 31_557_600_000L

/** The [PER_YEAR] clearest of each year, so they stand for every age the person was photographed at. */
internal fun references(placed: List<Placed>, vectors: FaceGraph.Vectors): Map<Who, IntArray> =
    placed
        .filter { it.who != null && vectors.has(it.face.id) }
        .groupBy { it.who!! }
        .mapValues { (_, theirs) ->
            val sure = theirs.filter { it.how == How.Confirmed }.ifEmpty { theirs }
            sure
                .groupBy { it.face.taken / YEAR }
                .toSortedMap()
                .values
                .flatMap { year ->
                    year
                        .sortedWith(
                            compareByDescending<Placed> { it.face.clarity }.thenBy { it.face.id },
                        ).take(PER_YEAR)
                }.map { vectors.indexOf(it.face.id) }
                .toIntArray()
        }

/** Mean cosine to the [NEAREST] nearest references, so a child is matched with faces of the age they were then. */
internal fun State.likeness(at: Int, who: Who): Float {
    val refs = references[who] ?: return -1f
    val best = FloatArray(minOf(NEAREST, refs.size)) { -2f }
    for (r in refs) {
        val c = vectors.cosine(at, r)
        if (c <= best[best.size - 1]) continue
        var i = best.size - 1
        while (i > 0 && best[i - 1] < c) {
            best[i] = best[i - 1]
            i--
        }
        best[i] = c
    }
    return best.average().toFloat()
}

/**
 * What may be [id] (a person or a group), most alike first, at most [SUGGESTIONS]: groups no one
 * has, and other persons, none under [profile]'s floors. A candidate is scored by the mean
 * [likeness] of its faces to [id] (at most [SAMPLE] of its clearest), after a cheap first cut by
 * its centre ([SHORTLIST] kept). Left out:
 * - groups someone has, and groups with no good face;
 * - what [id] refused: [REFUSED] or more of its faces, or half of them, rejected for [id];
 * - what shares more than a tenth of its photos with [id] (someone beside them);
 * - other persons under the same-person floor, and hidden ones.
 */
internal fun State.suggest(id: String, profile: FaceProfile): List<Suggestion> {
    val who = Who.of(id) ?: return emptyList()
    val floor = profile.suggestFloor
    val refs = references[who] ?: return emptyList()
    val photos = facesOf(who).mapTo(HashSet()) { it.face.content }
    val rejected = rejected(who)
    val centre = FloatArray(vectors.dimension).also { c -> refs.forEach { vectors.addTo(c, it) } }

    class Candidate(val who: Who, val faces: List<Placed>, val person: Boolean, val scored: List<Placed> = faces)
    val candidates =
        groups
            .filter { (gid, members) ->
                Who.Group(gid) != who && members.all { it.who !is Who.Person } &&
                    members.any { it.face.tier == FaceQuality.Tier.Good }
            }.map { (gid, members) -> Candidate(Who.Group(gid), members, person = false) } +
            references.keys
                .filter { it is Who.Person && it != who && it.id !in hidden }
                .map { who ->
                    val faces = facesOf(who)
                    Candidate(who, faces, person = true, scored = faces.filter { vectors.has(it.face.id) })
                }
    return candidates
        .asSequence()
        .filter { c ->
            val refused = c.faces.count { it.face.id in rejected }
            refused < REFUSED && refused * 2 < c.faces.size &&
                c.faces.mapTo(HashSet()) { it.face.content }.count { it in photos } * 10 <= c.faces.size
        }.map { c ->
            c to c.scored.sumOf { vectors.dot(vectors.indexOf(it.face.id), centre).toDouble() } / c.scored.size
        }.sortedWith(compareByDescending<Pair<Candidate, Double>> { it.second }.thenBy { it.first.who.id })
        .take(SHORTLIST)
        .mapNotNull { (c, _) ->
            val sample =
                c.scored
                    .filter { it.face.id !in rejected }
                    .sortedWith(compareByDescending<Placed> { it.face.clarity }.thenBy { it.face.id })
                    .take(SAMPLE)
                    .map { it to likeness(vectors.indexOf(it.face.id), who) }
            if (sample.isEmpty()) return@mapNotNull null
            val score = sample.sumOf { it.second.toDouble() }.toFloat() / sample.size
            if (score < if (c.person) maxOf(floor, profile.sameFloor) else floor) return@mapNotNull null
            val shown =
                if (c.person) {
                    sample
                } else {
                    c.faces.filter { it.face.id !in rejected }.map { it to likeness(vectors.indexOf(it.face.id), who) }
                }
            Suggestion(
                c.who.id,
                shown.sortedBy { it.second }.map { it.first.face.key },
                score,
                c.person,
                places = if (c.person) c.faces.size else shown.size,
            )
        }.sortedWith(compareByDescending<Suggestion> { it.score }.thenBy { it.group })
        .take(SUGGESTIONS)
        .toList()
}

/** How often the user answers yes to a suggestion: 97% when its score is under 0.40, 99.8% from there. */
private fun yesRate(score: Float) = if (score < 0.40f) 0.97 else 0.998

/**
 * [suggest] for every named, shown person in one list, by faces a yes is expected to place
 * ([Suggestion.places] × the rate of yes at its score) first, then score, then IDs. Each group and
 * each pair of persons is kept once, as its best question, so one yes leaves no other card stale.
 */
internal fun State.questions(profile: FaceProfile): List<People.Question> =
    chosen.persons.values
        .filter { it.name != null && !it.hidden }
        .flatMap { p -> suggest(p.id, profile).map { People.Question(p.id, it) } }
        .sortedWith(
            compareByDescending<People.Question> { it.suggestion.places * yesRate(it.suggestion.score) }
                .thenByDescending { it.suggestion.score }
                .thenBy { it.suggestion.group }
                .thenBy { it.person },
        ).distinctBy { q -> if (q.suggestion.person) setOf(q.person, q.suggestion.group) else q.suggestion.group }

internal fun State.candidates(face: FaceKey): List<String> {
    val asked = byKey[face]?.takeIf { vectors.has(it.face.id) } ?: return emptyList()
    val at = vectors.indexOf(asked.face.id)
    return references.keys
        .filter { it is Who.Person && it.id !in hidden }
        .map { it.id to likeness(at, it) }
        .sortedWith(compareByDescending<Pair<String, Float>> { it.second }.thenBy { it.first })
        .take(CANDIDATES)
        .map { it.first }
}
