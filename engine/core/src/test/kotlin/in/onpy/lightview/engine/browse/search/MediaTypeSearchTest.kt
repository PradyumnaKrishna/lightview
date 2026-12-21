// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.browse.search
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.browse.timeline.ItemQuery
import `in`.onpy.lightview.engine.browse.timeline.Timeline
import `in`.onpy.lightview.engine.data.kept.PreviewFiles
import `in`.onpy.lightview.engine.library.scan.Scanner
import `in`.onpy.lightview.engine.media.tags.testJpeg
import `in`.onpy.lightview.engine.readDetails
import `in`.onpy.lightview.engine.source.FakeMediaSource
import kotlinx.coroutines.test.runTest
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals

class MediaTypeSearchTest {
    private val catalog = TestCatalog()
    private val source = FakeMediaSource()

    private val timeline =
        Timeline(catalog.db, PreviewFiles(createTempDirectory().toFile(), createTempDirectory().toFile()))

    private suspend fun search(vararg types: MediaType): Set<String> {
        val chosen = if (types.isEmpty()) emptyList() else listOf(Clause(types.map { Filter.Type(it) }))
        return timeline.items(ItemQuery.Search(chosen), limit = 100).map { it.name }.toSet()
    }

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
            readDetails(catalog, source)
            setMetadata("PXL_1.MP.jpg", "motion_video_length = 1000")
            setMetadata("IMG_2.HEIC", "live_photo_id = 'A'")
            setMetadata("IMG_2.MOV", "live_photo_id = 'A'")
            setMetadata("pano.jpg", "width = 9000, height = 3000")

            assertEquals(setOf("clip.mp4"), search(MediaType.Video))
            assertEquals(setOf("PXL_1.MP.jpg"), search(MediaType.MotionPhoto))
            assertEquals(setOf("IMG_2.HEIC"), search(MediaType.LivePhoto))
            assertEquals(setOf("DSC_1.DNG"), search(MediaType.Raw))
            assertEquals(setOf("Screenshot_20250101.png"), search(MediaType.Screenshot))
            assertEquals(setOf("pano.jpg"), search(MediaType.Panorama))
            assertEquals(setOf("DSC_1.DNG", "pano.jpg"), search(MediaType.Raw, MediaType.Panorama))
            // The Live Photo's video is folded into its still.
            assertEquals(names.toSet() - "IMG_2.MOV", search())
        }
}
