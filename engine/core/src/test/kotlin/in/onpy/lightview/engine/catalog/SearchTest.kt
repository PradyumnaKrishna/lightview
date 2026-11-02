// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.catalog

import `in`.onpy.lightview.engine.FakeMediaSource
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.metadata.MetadataProcessor
import `in`.onpy.lightview.engine.metadata.testJpeg
import `in`.onpy.lightview.engine.noZones
import `in`.onpy.lightview.engine.places.PlaceProcessor
import `in`.onpy.lightview.engine.places.placesTable
import `in`.onpy.lightview.engine.scan.Scanner
import `in`.onpy.lightview.engine.testKept
import `in`.onpy.lightview.engine.user.AlbumName
import `in`.onpy.lightview.engine.user.Fingerprint
import `in`.onpy.lightview.engine.user.Mark
import kotlinx.coroutines.test.runTest
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals

class SearchTest {
    private val catalog = TestCatalog()
    private val choices = catalog.userData()
    private val source = FakeMediaSource()

    private fun search(word: String) =
        catalog.db.browseQueries
            .search(
                word = "%$word%",
                fromMillis = null,
                toMillis = null,
                anyType = true,
                photos = false,
                videos = false,
                motionPhotos = false,
                livePhotos = false,
                raw = false,
                rawExtensions = emptySet(),
                screenshots = false,
                panoramas = false,
                camera = null,
                city = null,
                region = null,
                country = null,
                limit = 100,
            ).executeAsList()
            .map { it.name }

    private fun fingerprintOf(locator: String) =
        Fingerprint(
            catalog.db.assetMetadataQueries
                .fingerprintsOf(
                    listOf(catalog.assetAt(locator)!!.id),
                ).executeAsOne()
                .fingerprint,
        )

    @Test
    fun `items are found by place and album name, and hidden ones never`() =
        runTest {
            source.put("beach.jpg", testJpeg("2025:07:14 18:32:10"))
            source.put("party.jpg", testJpeg("2025:07:15 21:00:00"))
            source.put("secret.jpg", testJpeg("2025:07:16 08:00:00"))
            Scanner(catalog.db).scan(catalog.sourceId, source)
            MetadataProcessor(
                catalog.db,
                testKept(),
                choices,
                noZones,
                deviceZone = ZoneOffset.UTC,
            ).process(catalog.sourceId, source, null)
            // Positions as metadata extraction records them from GPS tags.
            catalog.driver.execute(null, "UPDATE asset_metadata SET latitude = 15.544, longitude = 73.755", 0)
            PlaceProcessor(catalog.db, { placesTable("15.4909\t73.8278\tPanaji\tGoa\tIndia\tAsia/Kolkata") }).process()
            val album = choices.createAlbum(AlbumName.parse("Birthday")!!)
            choices.addToAlbum(album, setOf(fingerprintOf("party.jpg")))
            choices.mark(setOf(fingerprintOf("secret.jpg")), Mark.Hidden, on = true)

            assertEquals(listOf("party.jpg", "beach.jpg"), search("goa"))
            assertEquals(listOf("party.jpg"), search("birthday"))
            // Hidden items are not counted among a place's photos either.
            assertEquals(
                2,
                catalog.db.browseQueries
                    .places()
                    .executeAsOne()
                    .count,
            )
        }
}
