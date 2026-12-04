// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library

import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.catalog.db.People_face
import `in`.onpy.lightview.engine.catalog.db.People_person
import `in`.onpy.lightview.engine.metadata.testJpeg
import `in`.onpy.lightview.engine.user.AlbumName
import `in`.onpy.lightview.engine.user.Fingerprint
import `in`.onpy.lightview.engine.user.Mark
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Duration
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class LibraryTest {
    private val pipeline = PipelineHarness()
    private val library = Library(pipeline.catalog.db, pipeline.files)
    private val july14 = LocalDate.parse("2025-07-14")
    private val july15 = LocalDate.parse("2025-07-15")

    private suspend fun signatures() = library.days().associate { it.day to it.signature }

    @Test
    fun `a day's signature moves when its tiles change, and the change feed reports it`() =
        runBlocking {
            pipeline.source.put("a.jpg", testJpeg("2025:07:14 10:00:00"))
            pipeline.source.put("b.jpg", testJpeg("2025:07:15 10:00:00"))
            pipeline.list()
            pipeline.readDetails()
            val changes = library.changes(Duration.ofMillis(10)).flowOn(Dispatchers.Default).produceIn(this)
            withTimeout(5_000) { changes.receive() } // the first emission: fetch now

            val unthumbed = signatures()
            pipeline.deriveThumbnails()
            val thumbed = signatures()
            assertNotEquals(unthumbed[july14], thumbed[july14])

            val id = pipeline.catalog.assetAt("a.jpg")!!.id
            val fingerprint =
                pipeline.catalog.db.assetMetadataQueries
                    .fingerprintsOf(listOf(id))
                    .executeAsOne()
                    .fingerprint!!
            pipeline.catalog.userData(pipeline.user).mark(setOf(Fingerprint(fingerprint)), Mark.Favorite, on = true)
            val marked = signatures()
            assertNotEquals(thumbed[july14], marked[july14])
            assertEquals(thumbed[july15], marked[july15])

            withTimeout(5_000) { changes.receive() }
            changes.cancel()
        }

    @Test
    fun `an album's cover is its chosen item while shown, else its newest`() =
        runBlocking {
            pipeline.source.put("a.jpg", testJpeg("2025:07:14 10:00:00"))
            pipeline.source.put("b.jpg", testJpeg("2025:07:15 10:00:00"))
            pipeline.list()
            pipeline.readDetails()
            val choices = pipeline.catalog.userData(pipeline.user)
            val (a, b) = listOf("a.jpg", "b.jpg").map(::fingerprintOf)
            val trip = choices.createAlbum(AlbumName.parse("Trip")!!)
            choices.addToAlbum(trip, setOf(a, b))
            choices.createAlbum(AlbumName.parse("Empty")!!)
            val covers = suspend { library.albums().associate { it.name to it.cover?.name } }

            assertEquals(mapOf("Trip" to "b.jpg", "Empty" to null), covers())
            choices.setAlbumCover(trip, a)
            assertEquals("a.jpg", covers()["Trip"])
            choices.mark(setOf(a), Mark.Hidden, on = true)
            assertEquals("b.jpg", covers()["Trip"])
        }

    private fun fingerprintOf(locator: String) =
        Fingerprint(
            pipeline.catalog.db.assetMetadataQueries
                .fingerprintsOf(listOf(pipeline.catalog.assetAt(locator)!!.id))
                .executeAsOne()
                .fingerprint!!,
        )

    @Test
    fun `the newest days are the timeline's first days, whole, back to the item asked for`() =
        runBlocking {
            pipeline.source.put("a.jpg", testJpeg("2025:07:13 10:00:00"))
            pipeline.source.put("b.jpg", testJpeg("2025:07:14 09:00:00"))
            pipeline.source.put("c.jpg", testJpeg("2025:07:14 10:00:00"))
            pipeline.source.put("d.jpg", testJpeg("2025:07:15 10:00:00"))
            pipeline.list()
            pipeline.readDetails()

            val all = library.days()
            assertEquals(all.take(2), library.newestDays(2))
            assertEquals(all, library.newestDays(10))
        }

    @Test
    fun `people's changes skip thumbnails and wake on the people mirror`() =
        runBlocking {
            pipeline.source.put("a.jpg", testJpeg("2025:07:14 10:00:00"))
            pipeline.list()
            pipeline.readDetails()
            val changes = library.peopleShown(Duration.ofMillis(10)).flowOn(Dispatchers.Default).produceIn(this)
            withTimeout(5_000) { changes.receive() }

            pipeline.deriveThumbnails()
            val afterThumbnails = withTimeoutOrNull(300) { changes.receive() }
            pipeline.catalog.db.peopleQueries
                .putPerson(People_person("asha", "Asha", 0, null))

            assertNull(afterThumbnails)
            withTimeout(5_000) { changes.receive() }
            changes.cancel()
        }

    @Test
    fun `a rename moves no day's signature, since no tile shows a name`() =
        runBlocking {
            pipeline.source.put("a.jpg", testJpeg("2025:07:14 10:00:00"))
            pipeline.list()
            pipeline.readDetails()
            val before = signatures()

            val file =
                pipeline.catalog.db.sourceObjectQueries
                    .knownForSource(pipeline.catalog.sourceId)
                    .executeAsOne()
            pipeline.catalog.db.sourceObjectQueries
                .markSeen("renamed.jpg", file.parent_path, scan = 0, id = file.id)

            assertEquals(before, signatures())
        }

    @Test
    fun `a photo turned a quarter by its orientation shows as tall as it is wide`() {
        val tile =
            TimelineItem(
                id = "a",
                isVideo = false,
                localDateTime = july14.atStartOfDay(),
                name = "a.jpg",
                durationMs = null,
                width = 4000,
                height = 3000,
                orientation = 6,
                isMotionPhoto = false,
                isLivePhoto = false,
                thumbnailPath = null,
                isFavorite = false,
                markable = true,
            )

        assertEquals(3000L to 4000L, tile.shownWidth to tile.shownHeight)
    }

    @Test
    fun `a hidden photo counts for no one in People, and leaves the person's photos`() =
        runBlocking {
            listOf("a", "b", "c").forEachIndexed {
                hour,
                name,
                ->
                pipeline.source.put("$name.jpg", testJpeg("2025:07:14 1$hour:00:00"))
            }
            pipeline.list()
            pipeline.readDetails()
            val fingerprints =
                listOf("a", "b", "c").associateWith { name ->
                    val id = pipeline.catalog.assetAt("$name.jpg")!!.id
                    pipeline.catalog.db.assetMetadataQueries
                        .fingerprintsOf(listOf(id))
                        .executeAsOne()
                        .fingerprint!!
                }
            val people = pipeline.catalog.db.peopleQueries
            people.putPerson(People_person("asha", "Asha", 0, null))
            fingerprints.values.forEach { fp ->
                people.putFace(
                    People_face("$fp:100,100,300,300", fp, fp, 100, 100, 300, 300, 0.9, "asha", "grouped", null),
                )
            }
            pipeline.catalog
                .userData(
                    pipeline.user,
                ).mark(setOf(Fingerprint(fingerprints.getValue("c"))), Mark.Hidden, on = true)

            assertEquals(2, library.people().single().photos)
            assertEquals(2, library.count(ItemQuery.Person("asha")))
        }

    @Test
    fun `a small face is at the back unless it is named`() =
        runBlocking {
            pipeline.source.put("a.jpg", testJpeg("2025:07:14 10:00:00"))
            pipeline.list()
            pipeline.readDetails()
            val id = pipeline.catalog.assetAt("a.jpg")!!.id
            val fp =
                pipeline.catalog.db.assetMetadataQueries
                    .fingerprintsOf(listOf(id))
                    .executeAsOne()
                    .fingerprint!!
            val people = pipeline.catalog.db.peopleQueries
            people.putPerson(People_person("asha", "Asha", 0, null))

            // Its size is unknown, so its master counts as 1440 px square: 30 thousandths are 43 px, 20 are 29.
            fun face(x0: Long, side: Long, person: String?) {
                val (x1, y1) = x0 + side to 100 + side
                people.putFace(People_face("$fp:$x0,100,$x1,$y1", fp, fp, x0, 100, x1, y1, 0.9, person, null, null))
            }
            face(100, 30, null)
            face(400, 20, null)
            face(700, 20, "asha")

            assertEquals(listOf(false, true, false), library.facesIn(id).map { it.atBack })
        }
}
