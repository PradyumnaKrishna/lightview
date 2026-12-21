// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.details

import `in`.onpy.lightview.engine.catalog.db.Asset_area
import `in`.onpy.lightview.engine.catalog.db.Asset_place
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.media.places.AreaCode
import `in`.onpy.lightview.engine.media.places.Place
import `in`.onpy.lightview.engine.media.places.PlaceLevel
import `in`.onpy.lightview.engine.media.places.Places
import `in`.onpy.lightview.engine.catalog.db.Place as PlaceRow

/** Reads no files, so it needs no budget; the table is loaded only when something needs naming. */
internal class PlaceProcessor(
    private val catalog: CatalogDatabase,
    private val loadPlaces: () -> Places,
    private val batchSize: Long = 500,
) {
    fun anyPending(): Boolean =
        catalog.placeQueries
            .pendingPlaces(Places.VERSION, 1)
            .executeAsList()
            .isNotEmpty()

    fun process(keepGoing: () -> Boolean = { true }): Int {
        val queries = catalog.placeQueries
        queries.removeStale()
        var places: Places? = null
        var named = 0
        while (keepGoing()) {
            val batch = queries.pendingPlaces(Places.VERSION, batchSize).executeAsList()
            if (batch.isEmpty()) break
            val table = places ?: loadPlaces().also { places = it }
            val rows = HashMap<String, PlaceRow>()
            catalog.transaction {
                for (item in batch) {
                    val located = table.locate(item.latitude!!, item.longitude!!)
                    val place = located.place
                    val area = place?.area
                    queries.putPlace(
                        Asset_place(
                            item.asset_id,
                            Places.VERSION,
                            place?.name,
                            place?.region?.name,
                            place?.country?.name,
                            place?.id,
                            area?.country,
                            area?.admin1,
                            area?.admin2,
                        ),
                    )
                    queries.clearAreas(item.asset_id)
                    for (area in located.areas) {
                        queries.putArea(Asset_area(item.asset_id, area.city.id, if (area.inside) 1L else 0L, area.km))
                        rows.add(area.city)
                    }
                    place?.let {
                        rows.add(it)
                        rows.addParents(it)
                    }
                }
                rows.values.forEach(queries::putPlaceRow)
            }
            named += batch.size
        }
        // Photos deleted or left without a position leave places behind too.
        queries.pruneUnused()
        return named
    }

    private fun HashMap<String, PlaceRow>.add(place: Place) {
        addRow(place.id, place.level, place.name, place.otherNames.ifEmpty { null }, place.population, place.area)
    }

    /** Its district, region and country: only for a photo's own place, as only those count. */
    private fun HashMap<String, PlaceRow>.addParents(place: Place) {
        val areas =
            listOf(
                place.country to PlaceLevel.Country,
                place.region to PlaceLevel.Region,
                place.district to PlaceLevel.District,
            )
        for ((area, level) in areas) {
            area?.name?.let { addRow(area.code.id, level, it, area.otherNames.ifEmpty { null }, 0, area.code) }
        }
    }

    private fun HashMap<String, PlaceRow>.addRow(
        id: String,
        level: PlaceLevel,
        name: String,
        others: String?,
        population: Long,
        area: AreaCode?,
    ) {
        getOrPut(id) {
            PlaceRow(
                id,
                level.stored,
                name,
                others,
                population,
                area?.country,
                area?.admin1,
                area?.admin2,
            )
        }
    }
}
