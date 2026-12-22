// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.people

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.db.VisibleFaces

internal fun CatalogDatabase.peopleNow(): List<PersonSummary> {
    val faces = peopleQueries.visibleFaces().executeAsList().groupBy { it.person_id!! }
    val persons = peopleQueries.persons().executeAsList()
    val short = shortNames(persons.filter { it.hidden == 0L && it.id in faces }.mapNotNull { it.name })
    return persons
        .mapNotNull { p ->
            val shown = faces[p.id].orEmpty()
            if (shown.isEmpty()) return@mapNotNull null
            val cover =
                shown.firstOrNull { it.face_key == p.cover }
                    ?: shown.maxWith(compareBy<VisibleFaces>({ it.score }).thenByDescending { it.face_key })
            PersonSummary(
                id = p.id,
                name = p.name,
                shortName = p.name?.let { short[it] ?: it },
                hidden = p.hidden != 0L,
                cover = ItemFace(cover.item_id!!, cover.face_key, cover.x0, cover.y0, cover.x1, cover.y1),
                photos = shown.distinctBy { it.fingerprint }.size,
            )
        }.sortedWith(compareBy({ it.name == null }, { -it.photos }, { it.name.orEmpty() }, { it.id }))
}

/** The box is in thousandths of the upright photo's width and height. */
data class ItemFace(val itemId: String, val key: String, val x0: Long, val y0: Long, val x1: Long, val y1: Long)

/** [shortName]: as [shortNames] shows [name] among the visible named people; a hidden person's is its name. */
data class PersonSummary(
    val id: String,
    val name: String?,
    val shortName: String?,
    val hidden: Boolean,
    val cover: ItemFace,
    val photos: Int,
)

data class PeopleShown(
    val people: List<PersonSummary>,
    val moves: Map<String, String>,
    val changes: Long,
    val questionCount: Int = 0,
)
