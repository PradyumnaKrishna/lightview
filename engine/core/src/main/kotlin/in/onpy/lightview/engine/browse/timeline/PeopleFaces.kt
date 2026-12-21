// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.browse.timeline

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.db.VisibleFacesOf
import `in`.onpy.lightview.engine.data.db.IN_CHUNK
import `in`.onpy.lightview.engine.data.identity.FaceBox
import `in`.onpy.lightview.engine.media.preview.Previews
import `in`.onpy.lightview.engine.smart.people.ItemFace
import `in`.onpy.lightview.engine.smart.people.PersonMoves
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext

/** Matches the face model's size bar: smaller faces never build a group People shows. */
private const val SMALL_FACE = 40

/** The faces People's pages show: on items neither hidden, archived nor gone. Not analysis's `Faces`. */
class PeopleFaces internal constructor(
    private val db: CatalogDatabase,
    private val moves: PersonMoves,
    private val io: CoroutineContext = Dispatchers.IO,
    private val peopleOn: () -> Boolean = { false },
) {
    suspend fun ofPerson(personId: String): List<ItemFace> =
        withContext(io) {
            db.peopleQueries
                .visibleFacesOf(moves.resolve(personId))
                .executeAsList()
                .sortedWith(compareByDescending<VisibleFacesOf> { it.score }.thenBy { it.face_key })
                .map { ItemFace(it.item_id!!, it.face_key, it.x0, it.y0, it.x1, it.y1) }
        }

    suspend fun withKeys(keys: List<String>): List<ItemFace> =
        withContext(io) {
            val found =
                keys
                    .distinct()
                    .chunked(IN_CHUNK)
                    .flatMap { db.peopleQueries.visibleFacesWithKeys(it).executeAsList() }
                    .associateBy { it.face_key }
            keys.mapNotNull { k -> found[k]?.let { ItemFace(it.item_id!!, it.face_key, it.x0, it.y0, it.x1, it.y1) } }
        }

    /** Every face, a hidden person's included. Small faces are measured on the master, as analysis measures them. */
    suspend fun inItem(itemId: String): List<FaceInItem> =
        withContext(io) {
            val rows = db.peopleQueries.facesIn(itemId).executeAsList()
            val widest = rows.maxOfOrNull { it.x1 - it.x0 } ?: 0
            rows.map {
                // The master is the photo shrunk to MASTER_LONG_EDGE on its longer side, never grown.
                val turned = turned(it.orientation)
                val w = (if (turned) it.height else it.width) ?: Previews.MASTER_LONG_EDGE.toLong()
                val h = (if (turned) it.width else it.height) ?: Previews.MASTER_LONG_EDGE.toLong()
                val long = maxOf(w, h, 1)
                val side = maxOf((it.x1 - it.x0) * w, (it.y1 - it.y0) * h) / FaceBox.SCALE
                val onMaster = side * minOf(long, Previews.MASTER_LONG_EDGE.toLong()) / long
                FaceInItem(
                    face = ItemFace(itemId, it.face_key, it.x0, it.y0, it.x1, it.y1),
                    personId = it.person_id,
                    name = it.name,
                    personHidden = it.person_hidden == 1L,
                    atBack = it.name == null && (onMaster < SMALL_FACE || (it.x1 - it.x0) * 2 < widest),
                )
            }
        }

    internal suspend fun shownIn(itemId: String): List<FaceInItem>? =
        if (peopleOn()) inItem(itemId).filterNot { it.personHidden } else null
}

data class FaceInItem(
    val face: ItemFace,
    val personId: String?,
    val name: String?,
    val personHidden: Boolean,
    val atBack: Boolean,
)
