// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.details

import app.cash.sqldelight.db.QueryResult
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.library.scan.Scanner
import `in`.onpy.lightview.engine.media.places.placeLine
import `in`.onpy.lightview.engine.media.places.placesTable
import `in`.onpy.lightview.engine.media.tags.testJpeg
import `in`.onpy.lightview.engine.readDetails
import `in`.onpy.lightview.engine.source.FakeMediaSource
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class PlaceProcessorTest {
    private val places = placesTable(placeLine(1, "Panaji", 15.4909, 73.8278, population = 114_405, feature = "PPLA"))

    @Test
    fun `a photo losing its position loses its place rows`() =
        runTest {
            val catalog = TestCatalog()
            val source = FakeMediaSource()
            source.put("beach.jpg", testJpeg("2025:07:14 18:32:10"))
            Scanner(catalog.db).scan(catalog.sourceId, source)
            readDetails(catalog, source, user = catalog.choices())
            val processor = PlaceProcessor(catalog.db, { places })

            fun rows() =
                listOf("asset_place", "asset_area", "place").sumOf { table ->
                    catalog.driver
                        .executeQuery(null, "SELECT count(*) FROM $table", { c ->
                            c.next()
                            QueryResult.Value(c.getLong(0)!!)
                        }, 0)
                        .value
                }
            catalog.driver.execute(null, "UPDATE asset_metadata SET latitude = 15.544, longitude = 73.755", 0)
            processor.process()
            assertNotEquals(0, rows())

            catalog.driver.execute(null, "UPDATE asset_metadata SET latitude = NULL, longitude = NULL", 0)
            processor.process()
            assertEquals(0, rows())
        }
}
