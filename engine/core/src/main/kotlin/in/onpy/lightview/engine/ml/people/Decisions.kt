// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

import `in`.onpy.lightview.engine.ml.People.Face
import `in`.onpy.lightview.engine.user.FaceKey
import `in`.onpy.lightview.engine.user.Fingerprint
import `in`.onpy.lightview.engine.user.PersonChoices

/**
 * A choice names a face by key and is matched again on the same photo by box overlap, so it outlives new
 * models. Per person and face the newest decision stands.
 *
 * @property faces the faces to place, by ID: one per key (copies of a photo share theirs, the
 *   lowest ID standing), with a vector, without the boxes the user said are not a face.
 * @property confirmed each confirmed face's person.
 * @property rejected the persons each face was rejected for.
 * @property rejectedFor each person's rejected faces.
 * @property mergedIn faces confirmed for a person since merged into the one they are confirmed as now.
 */
internal class Decisions private constructor(
    val faces: List<Face>,
    private val onPhoto: Map<Fingerprint, List<Face>>,
    val confirmed: Map<Long, String>,
    val rejected: Map<Long, Set<String>>,
    val rejectedFor: Map<String, Set<Long>>,
    val mergedIn: Set<Long>,
) {
    fun find(key: FaceKey): Face? = match(onPhoto[key.fingerprint].orEmpty(), key)

    companion object {
        fun of(all: List<Face>, chosen: PersonChoices.Folded, vectors: FaceGraph.Vectors): Decisions {
            val unique = all.groupBy { it.key }.map { (_, same) -> same.minBy { it.id } }
            val uniqueOnPhoto = unique.groupBy { it.key.fingerprint }
            val notFaces =
                chosen.ignored.mapNotNullTo(mutableSetOf()) { key ->
                    match(uniqueOnPhoto[key.fingerprint].orEmpty(), key)?.id
                }
            val faces = unique.filter { it.id !in notFaces && vectors.has(it.id) }.sortedBy { it.id }
            val onPhoto = faces.groupBy { it.key.fingerprint }

            val newest = HashMap<Long, HashMap<String, PersonChoices.Decision>>()
            // Faces a person merged since into another was confirmed as, by where they went.
            val cameWith = HashMap<Long, MutableSet<String>>()
            for ((id, decided) in chosen.faces) {
                val person = chosen.resolve(id) ?: continue
                for ((key, decision) in decided) {
                    val face = match(onPhoto[key.fingerprint].orEmpty(), key) ?: continue
                    val byPerson = newest.getOrPut(face.id) { HashMap() }
                    if (byPerson[person]?.let { it < decision } != false) byPerson[person] = decision
                    if (id != person && decision.confirmed) cameWith.getOrPut(face.id) { HashSet() } += person
                }
            }
            val confirmed = HashMap<Long, String>()
            val rejected = HashMap<Long, Set<String>>()
            for ((face, byPerson) in newest) {
                byPerson.entries
                    .filter { it.value.confirmed }
                    .maxByOrNull { it.value }
                    ?.let { confirmed[face] = it.key }
                rejected[face] = byPerson.filterValues { !it.confirmed }.keys
            }
            val rejectedFor = HashMap<String, MutableSet<Long>>()
            rejected.forEach { (face, persons) ->
                persons.forEach { rejectedFor.getOrPut(it) { mutableSetOf() } += face }
            }
            val mergedIn = cameWith.filter { (face, into) -> confirmed[face] in into }.keys
            return Decisions(faces, onPhoto, confirmed, rejected, rejectedFor, mergedIn)
        }

        private fun match(faces: List<Face>, key: FaceKey): Face? {
            val box = key.box.edges
            return faces
                .map { it to Faces.iou(it.key.box.edges, box) }
                .filter { it.second >= Faces.SAME_FACE }
                .maxWithOrNull(compareBy<Pair<Face, Float>> { it.second }.thenByDescending { it.first.id })
                ?.first
        }
    }
}
