// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.catalog

import `in`.onpy.lightview.engine.FakeMediaSource
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.metadata.MetadataProcessor
import `in`.onpy.lightview.engine.metadata.testJpeg
import `in`.onpy.lightview.engine.noZones
import `in`.onpy.lightview.engine.scan.Scanner
import `in`.onpy.lightview.engine.testKept
import kotlinx.coroutines.test.runTest
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals

class LivePhotoTest {
    private val catalog = TestCatalog()
    private val source = FakeMediaSource()

    private fun liveVideo(locator: String) =
        catalog.db.browseQueries
            .details(catalog.assetAt(locator)!!.id)
            .executeAsOne()
            .live_video

    @Test
    fun `a Live Photo still moves only while its video is in the library`() =
        runTest {
            source.put("IMG_1.jpg", testJpeg("2025:07:14 18:32:10"))
            source.put("IMG_1.mov", testJpeg("2025:07:14 18:32:10"))
            source.put("IMG_2.jpg", testJpeg("2025:07:15 09:00:00"))
            Scanner(catalog.db).scan(catalog.sourceId, source)
            MetadataProcessor(catalog.db, testKept(), catalog.userData(), noZones, deviceZone = ZoneOffset.UTC)
                .process(catalog.sourceId, source, null)
            // Content Identifiers as metadata extraction records them; IMG_2's video was never added.
            for ((locator, liveId) in listOf("IMG_1.jpg" to "A", "IMG_1.mov" to "A", "IMG_2.jpg" to "B")) {
                val assetId = catalog.assetAt(locator)!!.id
                catalog.driver.execute(
                    null,
                    "UPDATE asset_metadata SET live_photo_id = '$liveId' WHERE asset_id = '$assetId'",
                    0,
                )
            }

            assertEquals(true, liveVideo("IMG_1.jpg"))
            assertEquals(false, liveVideo("IMG_2.jpg"))
        }
}
