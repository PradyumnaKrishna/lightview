// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.people

import `in`.onpy.lightview.engine.catalog.db.People_face
import `in`.onpy.lightview.engine.catalog.db.People_person
import `in`.onpy.lightview.engine.data.choices.PersonChoices
import `in`.onpy.lightview.engine.models.map

internal class Mirror(val persons: List<People_person>, val faces: List<People_face>) {
    fun withPersons(chosen: PersonChoices.Folded, decisions: Decisions) =
        Mirror(rows(chosen, decisions) + persons.filter { Who.of(it.id) is Who.Group }, faces)

    companion object {
        /** Groups nobody named need faces from two photos or more; smaller ones only wait to be suggested. */
        fun of(placed: List<Placed>, chosen: PersonChoices.Folded, decisions: Decisions): Mirror {
            val shown =
                placed
                    .filter { it.who is Who.Group }
                    .groupBy { it.who!! }
                    .filterValues { inside -> inside.mapTo(HashSet()) { it.face.content }.size >= 2 }
                    .keys
            val persons =
                rows(chosen, decisions) +
                    shown.map { it.id }.sorted().map { People_person(id = it, name = null, hidden = 0, cover = null) }
            val faces =
                placed.map { p ->
                    val f = p.face
                    val box = f.key.box
                    People_face(
                        face_key = f.key.toString(),
                        fingerprint = f.key.fingerprint.hex,
                        content_key = f.content,
                        x0 = box.x0.toLong(),
                        y0 = box.y0.toLong(),
                        x1 = box.x1.toLong(),
                        y1 = box.y1.toLong(),
                        score = f.cover,
                        person_id = p.who?.takeIf { it !is Who.Group || it in shown }?.id,
                        how = p.how?.dbValue,
                        group_id = p.group,
                    )
                }
            return Mirror(persons, faces)
        }

        private fun rows(chosen: PersonChoices.Folded, decisions: Decisions) =
            chosen.persons.values
                .sortedBy { it.id }
                .map { row(it, decisions) }

        fun row(p: PersonChoices.Person, decisions: Decisions?): People_person {
            val cover = p.cover?.let { if (decisions == null) it else decisions.find(it)?.key }
            return People_person(id = p.id, name = p.name, hidden = if (p.hidden) 1 else 0, cover = cover?.toString())
        }
    }
}
