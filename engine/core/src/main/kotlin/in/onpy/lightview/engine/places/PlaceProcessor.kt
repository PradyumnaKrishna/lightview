// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.places

import `in`.onpy.lightview.engine.catalog.db.Asset_place
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase

/** Reads no files, so it needs no budget; the table is loaded only when something needs naming. */
class PlaceProcessor(
    private val catalog: CatalogDatabase,
    private val loadPlaces: () -> Places,
    private val batchSize: Long = 500,
) {
    fun anyPending(): Boolean =
        catalog.placeQueries
            .pendingPlaces(Places.VERSION, 1)
            .executeAsList()
            .isNotEmpty()

    /** Names everything pending and returns how many assets were named. */
    fun process(shouldContinue: () -> Boolean = { true }): Int {
        val queries = catalog.placeQueries
        queries.removeStale()
        var places: Places? = null
        var named = 0
        while (shouldContinue()) {
            val batch = queries.pendingPlaces(Places.VERSION, batchSize).executeAsList()
            if (batch.isEmpty()) break
            val table = places ?: loadPlaces().also { places = it }
            catalog.transaction {
                for (item in batch) {
                    val place = table.nearest(item.latitude!!, item.longitude!!)
                    queries.putPlace(
                        Asset_place(item.asset_id, Places.VERSION, place?.city, place?.region, place?.country),
                    )
                }
            }
            named += batch.size
        }
        return named
    }
}
