// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.search

import app.cash.sqldelight.db.QueryResult
import `in`.onpy.lightview.engine.FakeMediaSource
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.library.Library
import `in`.onpy.lightview.engine.metadata.testJpeg
import `in`.onpy.lightview.engine.ml.PhotoScores
import `in`.onpy.lightview.engine.ml.PhotoSearch
import `in`.onpy.lightview.engine.places.PlaceProcessor
import `in`.onpy.lightview.engine.places.bengaluruAndGoa
import `in`.onpy.lightview.engine.preview.PreviewFiles
import `in`.onpy.lightview.engine.readDetails
import `in`.onpy.lightview.engine.scan.Scanner
import kotlinx.coroutines.test.runTest
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals

class SearchTest {
    private val catalog = TestCatalog()
    private val source = FakeMediaSource()
    private val library =
        Library(catalog.db, PreviewFiles(createTempDirectory().toFile(), createTempDirectory().toFile()))
    private val clock = Clock.fixed(Instant.parse("2026-12-08T12:00:00Z"), ZoneOffset.UTC)

    private fun search(scores: PhotoScores? = null) = Search(SearchIndex(catalog.db, home = { null }), scores, clock)

    private suspend fun add(vararg photos: Pair<String, String>) {
        photos.forEach { (name, taken) -> source.put(name, testJpeg(taken)) }
        Scanner(catalog.db).scan(catalog.sourceId, source)
        readDetails(catalog, source, user = catalog.userData())
    }

    /**
     * Photos named after Yelahanka (inside Bengaluru), 31 km and 40 km north (near it, the nearer
     * older), and in Goa; all in July 2025.
     */
    private suspend fun placed() {
        add(
            "yelahanka.jpg" to "2025:07:14 18:32:10",
            "near.jpg" to "2025:07:10 18:32:10",
            "north.jpg" to "2025:07:15 18:32:10",
            "goa.jpg" to "2025:07:13 18:32:10",
        )
        val at =
            mapOf(
                "yelahanka.jpg" to (13.1000 to 77.5960),
                "near.jpg" to (13.2500 to 77.5937),
                "north.jpg" to (13.3317 to 77.5937),
                "goa.jpg" to (15.544 to 73.755),
            )
        for ((name, position) in at) {
            catalog.driver.execute(
                null,
                "UPDATE asset_metadata SET latitude = ${position.first}, longitude = ${position.second} " +
                    "WHERE asset_id = '${catalog.assetAt(name)!!.id}'",
                0,
            )
        }
        PlaceProcessor(catalog.db, { bengaluruAndGoa() }).process()
    }

    private suspend fun names(ids: List<String>) = library.itemsOf(ids).map { it.name }

    private fun contentKey(name: String): String =
        catalog.driver
            .executeQuery(
                null,
                "SELECT content_key FROM asset_content WHERE asset_id = '${catalog.assetAt(name)!!.id}'",
                { c ->
                    c.next()
                    QueryResult.Value(c.getString(0)!!)
                },
                0,
            ).value

    /** Scores by photo name for each text, and the texts asked. */
    private inner class Scores(table: Map<String, Map<String, Float>>) : PhotoScores {
        private val byKey = table.mapValues { (_, scores) -> scores.mapKeys { contentKey(it.key) } }
        val asked = ArrayList<String>()

        override suspend fun scores(words: String, floor: Float): PhotoSearch.Scores {
            asked += words
            val found = byKey[words].orEmpty().filterValues { it >= floor }
            return PhotoSearch.Scores.Ready(found)
        }

        override fun indexingLeft() = 0

        override suspend fun prepare() = Unit
    }

    @Test
    fun `an unsure reading's words searched as words come under their own header`() =
        runTest {
            placed()
            // A typo of Panaji: the place is a guess, so the word is searched as a word too.
            val answer = search(Scores(mapOf("panaaji" to mapOf("near.jpg" to 0.3f)))).search(SearchRequest("panaaji"))

            assertEquals(listOf("goa.jpg", "near.jpg"), names(answer.items))
            assertEquals(listOf(Section(1, Section.Kind.OtherMatches)), answer.sections)
        }

    @Test
    fun `clauses that together hold nothing find nothing`() =
        runTest {
            placed()
            add("old.jpg" to "2019:03:02 10:00:00")

            assertEquals(emptyList(), search().search(SearchRequest("videos")).items)
            assertEquals(emptyList(), search().search(SearchRequest("goa 2019")).items)
        }

    @Test
    fun `words none of a filter's photos match leave the filter's photos`() =
        runTest {
            placed()
            assertEquals(listOf("goa.jpg"), names(search().search(SearchRequest("trip to goa")).items))
            // Photo search scoring more photos than the scan binds, none of them Goa's.
            val many =
                object : PhotoScores {
                    override suspend fun scores(words: String, floor: Float) =
                        PhotoSearch.Scores.Ready((0..10_000).associate { "elsewhere-$it" to 0.5f })

                    override fun indexingLeft() = 0

                    override suspend fun prepare() = Unit
                }
            assertEquals(listOf("goa.jpg"), names(search(many).search(SearchRequest("trip to goa")).items))
        }

    @Test
    fun `clauses set by hand hold in the one scan, excluding as well as including`() =
        runTest {
            placed()
            val notKarnataka = SearchRequest("", chosen = listOf(Clause(Filter.Place("IN.19"), Mode.None)))
            assertEquals(listOf("goa.jpg"), names(search().search(notKarnataka).items))
            val notVideos = SearchRequest("", chosen = listOf(Clause(Filter.Type(MediaType.Video), Mode.None)))
            assertEquals(4, search().search(notVideos).items.size)
        }

    @Test
    fun `names come first by score, then photos by score past the floor, and an excluded word counts against them`() =
        runTest {
            add(
                "beach.jpg" to "2025:07:14 18:32:10",
                "beach_party.jpg" to "2025:07:13 18:32:10",
                "dog.jpg" to "2025:07:12 18:32:10",
                "faint.jpg" to "2025:07:11 18:32:10",
            )
            val scores =
                Scores(
                    mapOf(
                        "beach" to
                            mapOf(
                                "beach.jpg" to 0.1f,
                                "beach_party.jpg" to 0.3f,
                                "dog.jpg" to 0.2f,
                                "faint.jpg" to 0.06f,
                            ),
                        "dogs" to mapOf("dog.jpg" to 0.25f),
                    ),
                )

            val answer = search(scores = scores).search(SearchRequest("beach"))
            assertEquals(listOf("beach_party.jpg", "beach.jpg", "dog.jpg"), names(answer.items))
            assertEquals(PhotoStatus.Ready(0), answer.status)

            assertEquals(
                listOf("beach_party.jpg", "beach.jpg"),
                names(search(scores = scores).search(SearchRequest("beach not dogs")).items),
            )
            assertEquals(listOf("beach", "beach", "dogs"), scores.asked)
        }

    @Test
    fun `a name that fills no clause matches names but never reaches the model`() =
        runTest {
            placed()
            val scores = Scores(emptyMap())

            search(scores = scores).search(SearchRequest("bengaluru goa"))

            assertEquals(emptyList(), scores.asked)
        }
}
