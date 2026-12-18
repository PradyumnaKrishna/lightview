// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.people

import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.browse.timeline.ItemQuery
import `in`.onpy.lightview.engine.browse.timeline.Library
import `in`.onpy.lightview.engine.data.identity.DisplayName
import `in`.onpy.lightview.engine.data.identity.FaceKey
import `in`.onpy.lightview.engine.models.Component
import `in`.onpy.lightview.engine.models.FakePixelDecoder
import `in`.onpy.lightview.engine.models.FakeRuntime
import `in`.onpy.lightview.engine.models.fakeCatalog
import `in`.onpy.lightview.engine.models.installFake
import `in`.onpy.lightview.engine.models.map
import `in`.onpy.lightview.engine.smart.analysis.FakeFaces
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class PeopleChangesTest {
    private val fake = FakeFaces()
    private val decoder = FakePixelDecoder(side = 256)

    private suspend fun library(of: Map<String, Int>): Pair<PipelineHarness, Library> {
        val h = PipelineHarness()
        val photos = of.flatMap { (who, count) -> (0 until count).map { "$who$it.jpg" } }
        h.indexed(*photos.toTypedArray())
        h.models.installFake(fakeCatalog().packFor(Component.People))
        val centres = of.keys.associateWith { fake.person() }
        var id = 0L
        val who = photos.associateWith { fake.face(++id, centres.getValue(it.take(1))) }
        val runtime = FakeRuntime().apply { faceIn = h.faces(decoder, who) }
        h.analysis(runtime, decoder).slice { true }
        h.people.refresh()
        return h to Library(h.catalog.db, h.files, h.people.moves)
    }

    @Test
    fun `a group nobody named shows with every photo of its person`() =
        runTest {
            val (_, library) = library(mapOf("a" to 8))

            val shown = library.people().single()

            assertEquals(null, shown.name)
            assertEquals(8, shown.photos)
        }

    @Test
    fun `naming a group makes it a person who keeps every photo of the group`() =
        runTest {
            val (h, library) = library(mapOf("a" to 8))
            val group = library.people().single().id

            val named = h.people.rename(group, DisplayName.parse("Asha"))
            h.people.refresh()

            val asha = assertIs<People.Undoable.Done>(named).id
            val person = library.people().single()
            assertEquals(asha to "Asha", person.id to person.name)
            assertEquals(8, person.photos)
        }

    @Test
    fun `naming a group and undoing it show before any regroup, with where the group went`() =
        runTest {
            val (h, library) = library(mapOf("a" to 8))
            val group = library.people().single().id

            val named = assertIs<People.Undoable.Done>(h.people.rename(group, DisplayName.parse("Asha")))
            val shown = library.peopleShown().first()
            h.people.undo(named.undo)
            val undone = library.peopleShown().first()

            assertEquals(Triple(named.id, "Asha", 8), shown.people.single().let { Triple(it.id, it.name, it.photos) })
            assertEquals(mapOf(group to named.id), shown.moves)
            assertEquals(Triple(group, null, 8), undone.people.single().let { Triple(it.id, it.name, it.photos) })
            assertEquals(emptyMap(), undone.moves)
        }

    @Test
    fun `removing photos from a named group under its old ID removes its faces`() =
        runTest {
            val (h, library) = library(mapOf("a" to 8))
            val group = library.people().single().id
            assertIs<People.Undoable.Done>(h.people.rename(group, DisplayName.parse("Asha")))

            h.people.removeItems(group, listOf(h.catalog.assetAt("a0.jpg")!!.id))
            h.people.refresh()

            assertEquals(7, library.people().single().photos)
        }

    @Test
    fun `a change the user makes reaches the people stream at once, whatever its pace`() =
        runBlocking {
            val (h, library) = library(mapOf("a" to 8))
            val shown = library.peopleShown(Duration.ofHours(1)).flowOn(Dispatchers.Default).produceIn(this)
            val group = withTimeout(5_000) { shown.receive() }.people.single().id

            h.people.rename(group, DisplayName.parse("Asha"))

            assertEquals("Asha", withTimeout(5_000) { shown.receive() }.people.single().name)
            shown.cancel()
        }

    @Test
    fun `a group's photos are its person's once named, and theirs they merged into`() =
        runTest {
            val (h, library) = library(mapOf("a" to 8))
            val keys =
                h.catalog.db.peopleQueries
                    .allFaces()
                    .executeAsList()
                    .map { FaceKey.parse(it.face_key)!! }
            val asha = h.people.newPerson(keys.take(3), DisplayName.parse("Asha"))
            h.people.decide(asha, keys.drop(3), confirmed = false)
            h.people.refresh()
            val group = library.people().single { it.name == null }.id

            val ravi = assertIs<People.Undoable.Done>(h.people.rename(group, DisplayName.parse("Ravi"))).id
            h.people.refresh()
            assertIs<People.Undoable.Done>(h.people.merge(asha, listOf(ravi)))
            h.people.refresh()

            assertEquals(listOf(8L, 8L), listOf(group, ravi).map { library.count(ItemQuery.Person(it)) })
        }

    @Test
    fun `a regroup that started before a change doesn't overwrite it`() =
        runTest {
            val (h, library) = library(mapOf("a" to 8))
            val asha =
                assertIs<People.Undoable.Done>(
                    h.people.rename(library.people().single().id, DisplayName.parse("Asha")),
                ).id
            val started = h.people.regroup()

            h.people.decide(asha, listOf(FaceKey.parse(library.personFaces(asha).first().key)!!), confirmed = false)
            h.people.commit(started)

            assertEquals(7, library.people().single().photos)
        }

    @Test
    fun `undoing the naming of a group puts the group back as it was`() =
        runTest {
            val (h, library) = library(mapOf("a" to 8))
            val group = library.people().single().id

            val named = assertIs<People.Undoable.Done>(h.people.rename(group, DisplayName.parse("Asha")))
            h.people.refresh()
            h.people.undo(named.undo)
            h.people.refresh()

            assertTrue(
                h.choices.people
                    .folded()
                    .persons
                    .isEmpty(),
            )
            assertEquals(null to 8, library.people().single().let { it.name to it.photos })
        }

    @Test
    fun `undoing the merge of a group into a person puts the group back`() =
        runTest {
            val (h, library) = library(mapOf("a" to 8))
            val keys =
                h.catalog.db.peopleQueries
                    .allFaces()
                    .executeAsList()
                    .map { FaceKey.parse(it.face_key)!! }
            val asha = h.people.newPerson(keys.take(3), DisplayName.parse("Asha"))
            h.people.decide(asha, keys.drop(3), confirmed = false)
            h.people.refresh()
            val group = library.people().single { it.name == null }.id

            val merged = assertIs<People.Undoable.Done>(h.people.merge(asha, listOf(group)))
            h.people.refresh()
            assertEquals(listOf(8), library.people().map { it.photos })
            h.people.undo(merged.undo)
            h.people.refresh()

            assertEquals(
                setOf(asha),
                h.choices.people
                    .folded()
                    .persons.keys,
            )
            assertEquals(setOf(3 to "Asha", 5 to null), library.people().map { it.photos to it.name }.toSet())
        }

    @Test
    fun `a rename after a person was made shows, and a face choice after it still regroups`() =
        runTest {
            val (h, library) = library(mapOf("a" to 8))
            val asha =
                assertIs<People.Undoable.Done>(
                    h.people.rename(library.people().single().id, DisplayName.parse("Asha")),
                ).id
            h.people.refresh()

            h.people.rename(asha, DisplayName.parse("Asha K"))
            h.people.refresh()
            val renamed = library.people().single()
            h.people.decide(asha, listOf(FaceKey.parse(library.personFaces(asha).first().key)!!), confirmed = false)
            h.people.refresh()

            assertEquals("Asha K" to 8, renamed.name to renamed.photos)
            assertEquals(7, library.people().single { it.id == asha }.photos)
        }

    @Test
    fun `two edits to a group before it regroups make one person`() =
        runTest {
            val (h, library) = library(mapOf("a" to 8))
            val group = library.people().single().id

            val first = assertIs<People.Undoable.Done>(h.people.rename(group, DisplayName.parse("Asha"))).id
            val second = assertIs<People.Outcome.Done>(h.people.setHidden(group, true)).id

            assertEquals(first, second)
            assertEquals(
                setOf(first),
                h.choices.people
                    .folded()
                    .persons.keys,
            )
        }

    @Test
    fun `a merge naming someone who doesn't exist changes nothing`() =
        runTest {
            val (h, library) = library(mapOf("a" to 8, "b" to 8))
            val groups = library.people().map { it.id }

            val merged = h.people.merge(groups[0], groups.drop(1) + "6f1c0b2e-0000-4000-8000-00000000dead")

            assertIs<People.Undoable.NotFound>(merged)
            assertTrue(
                h.choices.people
                    .folded()
                    .persons
                    .isEmpty(),
            )
        }

    @Test
    fun `merging a group into a person changes what People shows once, wholly`() =
        runTest {
            val (h, library) = library(mapOf("a" to 8))
            val keys =
                h.catalog.db.peopleQueries
                    .allFaces()
                    .executeAsList()
                    .map { FaceKey.parse(it.face_key)!! }
            val asha = h.people.newPerson(keys.take(3), DisplayName.parse("Asha"))
            h.people.decide(asha, keys.drop(3), confirmed = false)
            h.people.refresh()
            val group = library.people().single { it.name == null }.id
            var writes = 0
            h.catalog.db.peopleQueries
                .persons()
                .addListener { writes++ }

            assertIs<People.Undoable.Done>(h.people.merge(asha, listOf(group)))

            assertEquals(1, writes)
            assertEquals(listOf(8), library.people().map { it.photos })
        }
}
