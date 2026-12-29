// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.browse.viewer

import `in`.onpy.lightview.engine.browse.FakePlayers
import `in`.onpy.lightview.engine.browse.OriginalResult
import `in`.onpy.lightview.engine.browse.Players
import `in`.onpy.lightview.engine.browse.ViewResult
import `in`.onpy.lightview.engine.library.details.PlaceProcessor
import `in`.onpy.lightview.engine.media.places.placeLine
import `in`.onpy.lightview.engine.media.places.placesTable
import `in`.onpy.lightview.engine.source.Cause
import `in`.onpy.lightview.engine.source.readUpTo
import `in`.onpy.lightview.engine.work.OwnerReadGate
import kotlinx.coroutines.runBlocking
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ViewerTest {
    private val setup = ViewerSetup()
    private val viewer = setup.viewer
    private val source = setup.source

    @Test
    fun `a photo opened without fetching shows only a kept preview, and reads nothing`() =
        runBlocking {
            setup.harness.indexed("kept.jpg")
            setup.listed("new.jpg")
            val opens = source.opens

            assertIs<OpenResult.Photo>(viewer.open(setup.idOf("kept.jpg"), fetch = false))
            assertEquals(OpenResult.NotKept, viewer.open(setup.idOf("new.jpg"), fetch = false))
            assertEquals(opens, source.opens)
        }

    @Test
    fun `on a metered network with originals off mobile data, videos and unkept photos wait for Wi-Fi`() =
        runBlocking {
            setup.harness.indexed("PXL_1.MP.jpg")
            setup.setMetadata("PXL_1.MP.jpg", "motion_video_length = 100")
            setup.listed("new.jpg", "v.mp4")
            val poster = setup.harness.files.master(setup.harness.contentKey("v.mp4"))
            poster.apply { parentFile.mkdirs() }.writeBytes(ByteArray(1))
            val motion = setup.idOf("PXL_1.MP.jpg")
            val opens = source.opens

            setup.metered(originalsOnMobile = false)

            assertEquals(OpenResult.WaitingForWifi, viewer.open(setup.idOf("new.jpg")))
            assertEquals(OpenResult.WaitingForWifi, viewer.open(setup.idOf("v.mp4")))
            assertEquals(opens, source.opens)
            assertNull((viewer.open(motion) as OpenResult.Photo).motionClipUri)
            setup.metered(originalsOnMobile = true)
            assertEquals("motion:$motion", (viewer.open(motion) as OpenResult.Photo).motionClipUri)
        }

    @Test
    fun `opening a photo past the daily limit reads it and counts it`() =
        runBlocking {
            setup.listed("a.jpg")
            val read = source.bytesRead

            assertIs<OpenResult.Photo>(viewer.open(setup.idOf("a.jpg")))
            assertTrue(source.bytesRead > read)
            assertEquals(source.bytesRead - read, setup.budget.usedToday())
        }

    @Test
    fun `a video this phone can't play is too large before anything else is asked`() =
        runBlocking {
            val setup = ViewerSetup(players = FakePlayers(plays = false))
            setup.listed("v.mp4")
            setup.metered(originalsOnMobile = false)

            assertEquals(OpenResult.TooLarge, setup.viewer.open(setup.idOf("v.mp4")))
        }

    @Test
    fun `each item opens by its own link`() =
        runBlocking {
            setup.listed("v.mp4")
            setup.harness.indexed("IMG_1.jpg", "IMG_1.mov")
            setup.setMetadata("IMG_1.jpg", "live_photo_id = 'A'")
            setup.setMetadata("IMG_1.mov", "live_photo_id = 'A'")
            val (_, phoneVideo) = setup.harness.onPhone(setup.phone, "p.mp4")

            assertEquals("asset:${setup.idOf("v.mp4")}", (viewer.open(setup.idOf("v.mp4")) as OpenResult.Video).uri)
            assertEquals("phone:1", (viewer.open(phoneVideo) as OpenResult.Video).uri)
            val still = viewer.open(setup.idOf("IMG_1.jpg"), fetch = false) as OpenResult.Photo
            assertEquals("asset:${setup.idOf("IMG_1.mov")}", still.motionClipUri)
        }

    @Test
    fun `a phone photo is shown from its own file, no larger than 3072 px`() =
        runBlocking {
            val (_, photo) = setup.harness.onPhone(setup.phone)
            setup.phone.sizes[1] = 6000 to 4000

            val opened = viewer.open(photo) as OpenResult.Photo

            assertEquals(Triple(3072, 2048, 0L), Triple(opened.width, opened.height, opened.originalBytes))
            assertEquals(0, source.opens)
            assertEquals(0, setup.budget.usedToday())
        }

    @Test
    fun `a phone photo in the trash opens, and one deleted from it is gone`() =
        runBlocking {
            val (_, photo) = setup.harness.onPhone(setup.phone)
            setup.harness.catalog.driver
                .execute(null, "UPDATE source_object SET missing_since = 1", 0)

            setup.phone.inTrash = mapOf(1L to Instant.MAX)

            assertNull(assertIs<OpenResult.Photo>(viewer.open(photo)).masterPath, "Android opens it by path for no one")
            setup.phone.remove(1)
            assertEquals(OpenResult.Gone, viewer.open(photo))
        }

    @Test
    fun `a phone photo the app may no longer read says so`() =
        runBlocking {
            val (_, photo) = setup.harness.onPhone(setup.phone)
            setup.phone.refused = true

            assertEquals(OpenResult.NoPhoneAccess, viewer.open(photo))
        }

    @Test
    fun `an original already viewed opens on mobile data without asking`() =
        runBlocking {
            setup.listed("a.jpg")
            setup.originals.cached += setup.harness.contentKey("a.jpg")
            setup.metered(originalsOnMobile = false)

            assertIs<OriginalResult.Ready>(viewer.original(setup.idOf("a.jpg")))
            assertEquals(emptyList(), setup.downloads.ended)
        }

    @Test
    fun `an original not yet viewed waits for Wi-Fi on a metered network`() =
        runBlocking {
            setup.listed("a.jpg")
            setup.metered(originalsOnMobile = false)

            assertEquals(OriginalResult.WaitingForWifi, viewer.original(setup.idOf("a.jpg")))
            assertEquals(emptyList(), setup.downloads.ended)
        }

    @Test
    fun `an original that can't be written is unavailable`() =
        runBlocking {
            setup.listed("a.jpg")
            setup.originals.viewResult = ViewResult.Failed(Cause.NoSpace)

            assertEquals(OriginalResult.Failed(Cause.NoSpace), viewer.original(setup.idOf("a.jpg")))
        }

    @Test
    fun `a player's read counts against the day and is never limited`() =
        runBlocking {
            setup.listed("v.mp4")
            val used = setup.budget.usedToday()

            val file = viewer.forPlayer(setup.idOf("v.mp4"))!!.open()
            file.readUpTo(0, file.size.toInt())

            assertEquals(used + file.size, setup.budget.usedToday())
        }

    @Test
    fun `the user's fetching reads hold back background work, and a look without fetching doesn't`() =
        runBlocking {
            val gate = OwnerReadGate()
            val held = mutableListOf<Boolean>()
            val players =
                object : Players by FakePlayers() {
                    override fun plays(width: Int, height: Int) = true.also { held += gate.held() }
                }
            val setup = ViewerSetup(players = players, gate = gate)
            setup.listed("v.mp4", "a.jpg", "b.jpg")

            setup.viewer.open(setup.idOf("v.mp4"), fetch = false)
            assertEquals(listOf(false), held)
            held.clear()
            setup.source.onRead = { held += gate.held() }
            setup.viewer.open(setup.idOf("b.jpg"), fetch = true)
            setup.viewer.original(setup.idOf("a.jpg"))
            assertTrue(held.size > 1 && held.all { it }, "$held")
        }

    @Test
    fun `a photo's details name its place, region and country`() =
        runBlocking {
            setup.harness.indexed("beach.jpg", "sea.jpg")
            setup.setMetadata("beach.jpg", "latitude = 15.49, longitude = 73.83")
            setup.setMetadata("sea.jpg", "latitude = -40.0, longitude = -120.0")
            val places = placesTable(placeLine(1, "Panaji", 15.4909, 73.8278, feature = "PPLA"))
            PlaceProcessor(setup.harness.catalog.db, { places }).process()

            suspend fun named(photo: String) =
                viewer.details(setup.idOf(photo))!!.let { Triple(it.city, it.region, it.country) }
            assertEquals(Triple<String?, String?, String?>("Panaji", "Goa", "India"), named("beach.jpg"))
            assertEquals(Triple<String?, String?, String?>(null, null, null), named("sea.jpg"))
        }
}
