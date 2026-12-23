// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.people

import `in`.onpy.lightview.engine.catalog.db.Asset_face
import `in`.onpy.lightview.engine.data.choices.PersonChoices
import `in`.onpy.lightview.engine.catalog.db.Person as PersonRow

internal class Mirror(val persons: List<PersonRow>, val faces: List<Asset_face>) {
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
                    shown.map { it.id }.sorted().map { PersonRow(id = it, name = null, hidden = 0, cover = null) }
            val faces =
                placed.map { p ->
                    val f = p.face
                    val box = f.key.box
                    Asset_face(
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

        fun row(p: PersonChoices.Person, decisions: Decisions?): PersonRow {
            val cover = p.cover?.let { if (decisions == null) it else decisions.find(it)?.key }
            return PersonRow(id = p.id, name = p.name, hidden = if (p.hidden) 1 else 0, cover = cover?.toString())
        }
    }
}
