// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.catalog

import `in`.onpy.lightview.engine.FakeMediaSource
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.metadata.MetadataProcessor
import `in`.onpy.lightview.engine.metadata.testJpeg
import `in`.onpy.lightview.engine.noZones
import `in`.onpy.lightview.engine.scan.Scanner
import `in`.onpy.lightview.engine.source.MediaKind
import `in`.onpy.lightview.engine.testKept
import kotlinx.coroutines.test.runTest
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals

class MediaTypeSearchTest {
    private val catalog = TestCatalog()
    private val source = FakeMediaSource()

    private enum class Type { Photos, Videos, Motion, Live, Raw, Screenshots, Panoramas }

    private fun search(vararg types: Type) =
        catalog.db.browseQueries
            .search(
                word = "%",
                fromMillis = null,
                toMillis = null,
                anyType = types.isEmpty(),
                photos = Type.Photos in types,
                videos = Type.Videos in types,
                motionPhotos = Type.Motion in types,
                livePhotos = Type.Live in types,
                raw = Type.Raw in types,
                rawExtensions = MediaKind.rawExtensions,
                screenshots = Type.Screenshots in types,
                panoramas = Type.Panoramas in types,
                camera = null,
                city = null,
                region = null,
                country = null,
                limit = 100,
            ).executeAsList()
            .map { it.name }
            .toSet()

    private fun setMetadata(locator: String, assignments: String) =
        catalog.driver.execute(
            null,
            "UPDATE asset_metadata SET $assignments WHERE asset_id = '${catalog.assetAt(locator)!!.id}'",
            0,
        )

    @Test
    fun `each media type finds its items, and several find any of them`() =
        runTest {
            val names =
                listOf(
                    "IMG_1.jpg",
                    "clip.mp4",
                    "PXL_1.MP.jpg",
                    "IMG_2.HEIC",
                    "IMG_2.MOV",
                    "DSC_1.DNG",
                    "Screenshot_20250101.png",
                    "pano.jpg",
                )
            names.forEach { source.put(it, testJpeg("2025:07:14 18:32:10")) }
            Scanner(catalog.db).scan(catalog.sourceId, source)
            MetadataProcessor(catalog.db, testKept(), catalog.userData(), noZones, deviceZone = ZoneOffset.UTC)
                .process(catalog.sourceId, source, null)
            // What extraction records for these kinds of file.
            setMetadata("PXL_1.MP.jpg", "motion_video_length = 1000")
            setMetadata("IMG_2.HEIC", "live_photo_id = 'A'")
            setMetadata("IMG_2.MOV", "live_photo_id = 'A'")
            setMetadata("pano.jpg", "width = 9000, height = 3000")

            assertEquals(setOf("clip.mp4"), search(Type.Videos))
            assertEquals(setOf("PXL_1.MP.jpg"), search(Type.Motion))
            assertEquals(setOf("IMG_2.HEIC"), search(Type.Live))
            assertEquals(setOf("DSC_1.DNG"), search(Type.Raw))
            assertEquals(setOf("Screenshot_20250101.png"), search(Type.Screenshots))
            assertEquals(setOf("pano.jpg"), search(Type.Panoramas))
            assertEquals(setOf("DSC_1.DNG", "pano.jpg"), search(Type.Raw, Type.Panoramas))
            // The Live Photo's video is folded into its still.
            assertEquals(names.toSet() - "IMG_2.MOV", search())
        }
}
