// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.browse.search
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.browse.timeline.ItemQuery
import `in`.onpy.lightview.engine.browse.timeline.Timeline
import `in`.onpy.lightview.engine.data.choices.Mark
import `in`.onpy.lightview.engine.data.identity.Fingerprint
import `in`.onpy.lightview.engine.data.kept.PreviewFiles
import `in`.onpy.lightview.engine.library.details.PlaceProcessor
import `in`.onpy.lightview.engine.library.scan.Scanner
import `in`.onpy.lightview.engine.media.places.bengaluruAndGoa
import `in`.onpy.lightview.engine.media.places.placeLine
import `in`.onpy.lightview.engine.media.places.placesTable
import `in`.onpy.lightview.engine.media.tags.testJpeg
import `in`.onpy.lightview.engine.readDetails
import `in`.onpy.lightview.engine.source.FakeMediaSource
import kotlinx.coroutines.test.runTest
import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SearchIndexTest {
    private val catalog = TestCatalog()
    private val choices = catalog.choices()
    private val source = FakeMediaSource()

    private val timeline =
        Timeline(catalog.db, PreviewFiles(createTempDirectory().toFile(), createTempDirectory().toFile()))

    private val index = SearchIndex(catalog.db)

    private val search = Search(index, null, Clock.systemUTC(), catalog.db)

    private suspend fun search(words: String) =
        timeline.itemsOf(search.search(SearchRequest(words)).items).map { it.name }

    private fun fingerprintOf(locator: String) =
        Fingerprint(
            catalog.db.assetMetadataQueries
                .fingerprintsOf(
                    listOf(catalog.assetAt(locator)!!.id),
                ).executeAsOne()
                .fingerprint,
        )

    @Test
    fun `items are found by place, and hidden ones never`() =
        runTest {
            source.put("beach.jpg", testJpeg("2025:07:14 18:32:10"))
            source.put("party.jpg", testJpeg("2025:07:15 21:00:00"))
            source.put("secret.jpg", testJpeg("2025:07:16 08:00:00"))
            Scanner(catalog.db).scan(catalog.sourceId, source)
            readDetails(catalog, source, user = choices)
            catalog.driver.execute(null, "UPDATE asset_metadata SET latitude = 15.544, longitude = 73.755", 0)
            PlaceProcessor(catalog.db, { placesTable(placeLine(1, "Panaji", 15.4909, 73.8278)) }).process()
            choices.marks.mark(setOf(fingerprintOf("secret.jpg")), Mark.Hidden, on = true)

            assertEquals(listOf("party.jpg", "beach.jpg"), search("goa"))
            // Hidden items are not counted among a place's photos either.
            assertEquals(2, search.places().single { it.id == "1" }.count)
        }

    @Test
    fun `a country or region holds every photo in it, and a city the photos inside its area`() =
        runTest {
            val at =
                mapOf(
                    "yelahanka.jpg" to (13.1000 to 77.5960),
                    "north.jpg" to (13.3317 to 77.5937),
                    "goa.jpg" to (15.544 to 73.755),
                )
            at.keys.forEach { source.put(it, testJpeg("2025:07:14 18:32:10")) }
            Scanner(catalog.db).scan(catalog.sourceId, source)
            readDetails(catalog, source, user = choices)
            for ((name, position) in at) {
                catalog.driver.execute(
                    null,
                    "UPDATE asset_metadata SET latitude = ${position.first}, longitude = ${position.second} " +
                        "WHERE asset_id = '${catalog.assetAt(name)!!.id}'",
                    0,
                )
            }
            PlaceProcessor(catalog.db, { bengaluruAndGoa() }).process()

            suspend fun names(place: String) =
                timeline.items(ItemQuery.Search(listOf(Clause(Filter.Place(place))))).map { it.name }.sorted()

            assertEquals(listOf("goa.jpg", "north.jpg", "yelahanka.jpg"), names("IN"))
            assertEquals(listOf("north.jpg", "yelahanka.jpg"), names("IN.19"))
            // The picker names places as their chips do: two districts of one name say where they are.
            assertEquals(
                listOf("North Goa · Karnataka", "North Goa · Goa"),
                search.places().filter { it.id.endsWith(".627") }.map { it.name },
            )
        }

    @Test
    fun `words match the start of a word in a name, not any part of it`() =
        runTest {
            listOf(
                "berlin_wall.jpg",
                "inbox.png",
                "IMG_2023.jpg",
                "São_Paulo.jpg",
            ).forEach { source.put(it, testJpeg("2025:07:14 18:32:10")) }
            Scanner(catalog.db).scan(catalog.sourceId, source)
            readDetails(catalog, source, user = choices)

            assertEquals(listOf("inbox.png"), search("in"))
            assertEquals(listOf("berlin_wall.jpg"), search("berl"))
            assertEquals(listOf("berlin_wall.jpg"), search("wall"))
            assertEquals(listOf("IMG_2023.jpg"), search("img_2023"))
            assertEquals(listOf("São_Paulo.jpg"), search("sao paulo"))
        }

    @Test
    fun `a renamed file and a new one are found by their words from the next search`() =
        runTest {
            source.put("beach.jpg", testJpeg("2025:07:14 18:32:10"))
            Scanner(catalog.db).scan(catalog.sourceId, source)
            readDetails(catalog, source, user = choices)
            assertEquals(listOf("beach.jpg"), search("beach"))

            source.put("cove.jpg", testJpeg("2025:07:15 18:32:10"))
            Scanner(catalog.db).scan(catalog.sourceId, source)
            readDetails(catalog, source, user = choices)
            catalog.driver.execute(null, "UPDATE source_object SET name = 'dune.jpg' WHERE name = 'beach.jpg'", 0)

            assertEquals(emptyList(), search("beach"))
            assertEquals(listOf("dune.jpg"), search("dune"))
            assertEquals(listOf("cove.jpg"), search("cove"))
        }

    @Test
    fun `favourites are searched by their word, and archived photos never show`() =
        runTest {
            source.put("loved.jpg", testJpeg("2025:07:14 18:32:10"))
            source.put("old.jpg", testJpeg("2025:07:15 18:32:10"))
            Scanner(catalog.db).scan(catalog.sourceId, source)
            readDetails(catalog, source, user = choices)
            val both = setOf(fingerprintOf("loved.jpg"), fingerprintOf("old.jpg"))
            choices.marks.mark(both, Mark.Favorite, on = true)
            choices.marks.mark(setOf(fingerprintOf("old.jpg")), Mark.Archived, on = true)

            assertEquals(listOf("loved.jpg"), search("favourites"))
        }

    @Test
    fun `a favorite stands for its year, else the newest`() =
        runTest {
            source.put("june.jpg", testJpeg("2025:06:14 18:32:10"))
            source.put("july.jpg", testJpeg("2025:07:15 18:32:10"))
            source.put("older.jpg", testJpeg("2023:01:15 18:32:10"))
            source.put("old.jpg", testJpeg("2023:03:15 18:32:10"))
            Scanner(catalog.db).scan(catalog.sourceId, source)
            readDetails(catalog, source, user = choices)
            choices.marks.mark(setOf(fingerprintOf("june.jpg")), Mark.Favorite, on = true)

            val years = search.years()

            assertEquals(listOf(2025, 2023), years.map { it.year })
            assertEquals(listOf("june.jpg", "old.jpg"), timeline.itemsOf(years.map { it.itemId }).map { it.name })
        }

    @Test
    fun `a word with a combining mark starts only words it starts`() =
        runTest {
            listOf("ಬೆಂಗಳೂರು.jpg", "ಬಳ್ಳಾರಿ.jpg").forEach { source.put(it, testJpeg("2025:07:14 18:32:10")) }
            Scanner(catalog.db).scan(catalog.sourceId, source)
            readDetails(catalog, source, user = choices)

            assertEquals(listOf("ಬೆಂಗಳೂರು.jpg"), search("ಬೆಂ"))
            assertEquals(emptyList(), search("ಗಳೂ"))
        }

    @Test
    fun `a season falls by where the photo was taken, the phone's region standing in only without one`() {
        fun summer(year: Int? = null, home: String? = null) = SeasonMatcher(Filter.Season(Season.Summer, year), home)

        // Paris in July, Sydney in January, Delhi in April.
        assertTrue(summer().holds(LocalDate.of(2024, 7, 10), 48.85, "FR"))
        assertTrue(summer().holds(LocalDate.of(2024, 1, 10), -33.87, "AU"))
        assertFalse(summer().holds(LocalDate.of(2024, 7, 10), -33.87, "AU"))
        assertTrue(summer().holds(LocalDate.of(2024, 4, 10), 28.61, "IN"))
        // A southern summer belongs to the year it began.
        assertTrue(summer(2023).holds(LocalDate.of(2024, 1, 10), -33.87, "AU"))
        assertTrue(summer(home = "AU").holds(LocalDate.of(2024, 1, 10), null, null))
        // At sea off Europe, on an Australian phone.
        assertTrue(summer(home = "AU").holds(LocalDate.of(2024, 7, 10), 45.0, null))
    }

    @Test
    fun `names read while the library changes are read again after the last are given, at most every few seconds`() =
        runTest {
            var now = 0L
            val index =
                SearchIndex(
                    catalog.db,
                    refreshNames = Duration.ofSeconds(5),
                    nanos = { now },
                    background = { it.run() },
                )
            index.vocabulary()
            source.put("beach.jpg", testJpeg("2025:07:14 18:32:10"))
            Scanner(catalog.db).scan(catalog.sourceId, source)
            readDetails(catalog, source, user = choices)
            catalog.driver.execute(null, "UPDATE asset_metadata SET latitude = 15.544, longitude = 73.755", 0)
            PlaceProcessor(catalog.db, { placesTable(placeLine(1, "Panaji", 15.4909, 73.8278)) }).process()

            now = Duration.ofSeconds(1).toNanos()
            assertNull(index.vocabulary().pick(Filter.Place("1")))
            now = Duration.ofSeconds(6).toNanos()
            assertNull(index.vocabulary().pick(Filter.Place("1")))
            assertEquals("Panaji", index.vocabulary().pick(Filter.Place("1"))?.label)
        }
}
