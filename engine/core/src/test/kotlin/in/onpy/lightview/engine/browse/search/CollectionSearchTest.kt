// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.browse.search

import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.browse.FakePhoneMedia
import `in`.onpy.lightview.engine.browse.timeline.ItemQuery
import `in`.onpy.lightview.engine.browse.timeline.Timeline
import `in`.onpy.lightview.engine.browse.timeline.TimelineItem
import `in`.onpy.lightview.engine.browse.timeline.TrashContents
import `in`.onpy.lightview.engine.data.choices.Mark
import `in`.onpy.lightview.engine.data.identity.Fingerprint
import `in`.onpy.lightview.engine.data.kept.PreviewFiles
import `in`.onpy.lightview.engine.library.scan.Scanner
import `in`.onpy.lightview.engine.media.tags.testJpeg
import `in`.onpy.lightview.engine.readDetails
import `in`.onpy.lightview.engine.source.FakeMediaSource
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import java.time.Clock
import java.time.Instant
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals

/** A library of a plain beach photo, a favorite, two archived (one a favorite, one hidden too), one in the trash and one gone. */
class CollectionSearchTest {
    private val catalog = TestCatalog()
    private val choices = catalog.choices()
    private val phone = FakePhoneMedia().apply { inTrash = mapOf(7L to Instant.EPOCH) }
    private val trash = TrashContents(catalog.db, phone)
    private val index = SearchIndex(catalog.db, trash = trash)
    private val timeline =
        Timeline(
            catalog.db,
            PreviewFiles(createTempDirectory().toFile(), createTempDirectory().toFile()),
            searchIndex = index,
            trash = trash,
        )
    private val search = Search(index, null, Clock.systemUTC(), catalog.db)

    init {
        runBlocking {
            val source = FakeMediaSource()
            val names = listOf("plain", "loved", "archived", "archived-loved", "archived-hidden", "trashed", "gone")
            names.forEachIndexed { i, name -> source.put("beach-$name.jpg", testJpeg("2025:07:${14 + i} 18:32:10")) }
            Scanner(catalog.db).scan(catalog.sourceId, source)
            readDetails(catalog, source, user = choices)
            mark(Mark.Favorite, "loved", "archived-loved")
            mark(Mark.Archived, "archived", "archived-loved", "archived-hidden")
            mark(Mark.Hidden, "archived-hidden")
            sql("UPDATE folder SET on_phone = 1")
            sql("UPDATE source_object SET missing_since = 1, locator = '7' WHERE name = 'beach-trashed.jpg'")
            sql("UPDATE source_object SET missing_since = 1 WHERE name = 'beach-gone.jpg'")
        }
    }

    private fun sql(statement: String) = catalog.driver.execute(null, statement, 0)

    private fun mark(mark: Mark, vararg names: String) {
        val prints =
            names.map {
                val asset = catalog.assetAt("beach-$it.jpg")!!.id
                Fingerprint(
                    catalog.db.assetMetadataQueries
                        .fingerprintsOf(listOf(asset))
                        .executeAsOne()
                        .fingerprint,
                )
            }
        choices.marks.mark(prints.toSet(), mark, on = true)
    }

    private fun chosen(vararg collections: PhotoCollection) =
        if (collections.isEmpty()) emptyList() else listOf(Clause(collections.map(Filter::Collection)))

    private suspend fun byWord(vararg collections: PhotoCollection): Set<String> {
        val ids = search.search(SearchRequest("beach", chosen(*collections))).items
        return timeline.itemsOf(ids, collections.toSet()).names()
    }

    private suspend fun byDate(vararg collections: PhotoCollection) =
        timeline.items(ItemQuery.Search(chosen(*collections))).names()

    private fun List<TimelineItem>.names() = mapTo(HashSet()) { it.name.removePrefix("beach-").removeSuffix(".jpg") }

    @Test
    fun `the archive and the trash are searched only when chosen`() =
        runTest {
            assertEquals(setOf("plain", "loved"), byWord())
            assertEquals(setOf("archived", "archived-loved"), byWord(PhotoCollection.Archive))
            assertEquals(setOf("trashed"), byWord(PhotoCollection.Trash))
            assertEquals(byWord(PhotoCollection.Archive), byDate(PhotoCollection.Archive))
            assertEquals(byWord(PhotoCollection.Trash), byDate(PhotoCollection.Trash))
        }

    @Test
    fun `several collections find what is in any, an archived favorite only by the archive`() =
        runTest {
            assertEquals(setOf("loved", "trashed"), byWord(PhotoCollection.Favorites, PhotoCollection.Trash))
            assertEquals(
                setOf("loved", "archived", "archived-loved", "trashed"),
                byWord(*PhotoCollection.entries.toTypedArray()),
            )
        }

    @Test
    fun `their words are only words`() =
        runTest {
            assertEquals(emptyList(), search.search(SearchRequest("trash")).chips)
            assertEquals(emptyList(), search.search(SearchRequest("archive")).chips)
        }

    @Test
    fun `a selection tells how many are archived and in the trash`() =
        runTest {
            val ids = search.search(SearchRequest("beach", chosen(*PhotoCollection.entries.toTypedArray()))).items

            val summary = timeline.summary(ids)

            assertEquals(listOf(4L, 2L, 1L), listOf(summary.items, summary.archived, summary.trashed))
        }
}
