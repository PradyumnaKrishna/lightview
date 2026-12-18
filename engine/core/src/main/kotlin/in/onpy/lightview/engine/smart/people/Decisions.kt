// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.people

import `in`.onpy.lightview.engine.data.choices.PersonChoices
import `in`.onpy.lightview.engine.data.identity.FaceKey
import `in`.onpy.lightview.engine.data.identity.Fingerprint
import `in`.onpy.lightview.engine.models.map
import `in`.onpy.lightview.engine.smart.analysis.Faces
import `in`.onpy.lightview.engine.smart.analysis.edges
import `in`.onpy.lightview.engine.smart.people.People.Face

/**
 * A choice names a face by key and is matched again on the same photo by box overlap, so it outlives new
 * models. Per person and face the newest decision stands.
 *
 * @property faces one per key: copies of a photo share theirs, the lowest ID standing.
 */
internal class Decisions private constructor(
    val faces: List<Face>,
    private val onPhoto: Map<Fingerprint, List<Face>>,
    val confirmed: Map<Long, String>,
    val rejected: Map<Long, Set<String>>,
    val rejectedFor: Map<String, Set<Long>>,
) {
    fun find(key: FaceKey): Face? = match(onPhoto[key.fingerprint].orEmpty(), key)

    companion object {
        fun of(all: List<Face>, chosen: PersonChoices.Folded): Decisions {
            val unique = all.groupBy { it.key }.map { (_, same) -> same.minBy { it.id } }
            val uniqueOnPhoto = unique.groupBy { it.key.fingerprint }
            val notFaces =
                chosen.ignored.mapNotNullTo(mutableSetOf()) { key ->
                    match(uniqueOnPhoto[key.fingerprint].orEmpty(), key)?.id
                }
            val faces = unique.filter { it.id !in notFaces }.sortedBy { it.id }
            val onPhoto = faces.groupBy { it.key.fingerprint }

            val newest = HashMap<Long, HashMap<String, PersonChoices.Decision>>()
            for ((person, decided) in chosen.newest()) {
                for ((key, decision) in decided) {
                    val face = match(onPhoto[key.fingerprint].orEmpty(), key) ?: continue
                    newest.getOrPut(face.id) { HashMap() }.merge(person, decision, ::maxOf)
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
            return Decisions(faces, onPhoto, confirmed, rejected, rejectedFor)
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
