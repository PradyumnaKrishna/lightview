// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.people

import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.browse.timeline.ItemQuery
import `in`.onpy.lightview.engine.browse.timeline.PeopleFaces
import `in`.onpy.lightview.engine.browse.timeline.Timeline
import `in`.onpy.lightview.engine.data.identity.DisplayName
import `in`.onpy.lightview.engine.data.identity.FaceKey
import `in`.onpy.lightview.engine.models.Component
import `in`.onpy.lightview.engine.models.FakePixelDecoder
import `in`.onpy.lightview.engine.models.FakeRuntime
import `in`.onpy.lightview.engine.models.installFake
import `in`.onpy.lightview.engine.smart.analysis.FakeFaces
import `in`.onpy.lightview.engine.smart.analysis.fakePlans
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours

class PeopleChangesTest {
    private val fake = FakeFaces()
    private val decoder = FakePixelDecoder(side = 256)

    private suspend fun library(of: Map<String, Int>): Pair<PipelineHarness, Timeline> {
        val h = PipelineHarness()
        val photos = of.flatMap { (who, count) -> (0 until count).map { "$who$it.jpg" } }
        h.indexed(*photos.toTypedArray())
        h.models.installFake(fakePlans().packFor(Component.People))
        val centres = of.keys.associateWith { fake.person() }
        var id = 0L
        val who = photos.associateWith { fake.face(++id, centres.getValue(it.take(1))) }
        val runtime = FakeRuntime().apply { faceIn = h.faces(decoder, who) }
        h.analysis(runtime, decoder).slice { true }
        h.regrouped()
        return h to Timeline(h.catalog.db, h.files, h.people.moves)
    }

    @Test
    fun `a group nobody named shows with every photo of its person`() =
        runTest {
            val (h, _) = library(mapOf("a" to 8))

            val shown = h.peopleList().single()

            assertEquals(null, shown.name)
            assertEquals(8, shown.photos)
        }

    @Test
    fun `naming a group makes it a person who keeps every photo of the group`() =
        runTest {
            val (h, _) = library(mapOf("a" to 8))
            val group = h.peopleList().single().id

            val named = h.people.commands.rename(group, DisplayName.parse("Asha"))
            h.regrouped()

            val asha = assertIs<People.Undoable.Done>(named).id
            val person = h.peopleList().single()
            assertEquals(asha to "Asha", person.id to person.name)
            assertEquals(8, person.photos)
        }

    @Test
    fun `a cover the user chose can be undone, back to the one People chose`() =
        runTest {
            val (h, _) = library(mapOf("a" to 8))
            val group = h.peopleList().single()
            val other =
                h.people.regrouping.state!!.facesOf(Who.of(group.id)!!).map { it.face.key }.first {
                    it.toString() !=
                        group.cover.key
                }

            val chosen = assertIs<People.Undoable.Done>(h.people.commands.setCover(group.id, other))
            assertEquals(
                other.toString(),
                h
                    .peopleList()
                    .single()
                    .cover.key,
            )

            h.people.commands.undo(chosen.undo)
            assertEquals(
                group.cover.key,
                h
                    .peopleList()
                    .single()
                    .cover.key,
            )
        }

    @Test
    fun `naming a group and undoing it show before any regroup, with where the group went`() =
        runTest {
            val (h, _) = library(mapOf("a" to 8))
            val group = h.peopleList().single().id

            val named = assertIs<People.Undoable.Done>(h.people.commands.rename(group, DisplayName.parse("Asha")))
            val shown = h.people.shown().first()
            h.people.commands.undo(named.undo)
            val undone = h.people.shown().first()

            assertEquals(Triple(named.id, "Asha", 8), shown.people.single().let { Triple(it.id, it.name, it.photos) })
            assertEquals(mapOf(group to named.id), shown.moves)
            assertEquals(Triple(group, null, 8), undone.people.single().let { Triple(it.id, it.name, it.photos) })
            assertEquals(emptyMap(), undone.moves)
        }

    @Test
    fun `removing photos from a named group under its old ID removes its faces`() =
        runTest {
            val (h, _) = library(mapOf("a" to 8))
            val group = h.peopleList().single().id
            assertIs<People.Undoable.Done>(h.people.commands.rename(group, DisplayName.parse("Asha")))

            h.people.commands.removeItems(group, listOf(h.catalog.assetAt("a0.jpg")!!.id))
            h.regrouped()

            assertEquals(7, h.peopleList().single().photos)
        }

    @Test
    fun `a change the user makes reaches the people stream at once, whatever its pace`() =
        runBlocking {
            val (h, _) = library(mapOf("a" to 8))
            val shown =
                h.people
                    .shown(1.hours)
                    .flowOn(Dispatchers.Default)
                    .produceIn(this)
            val group = withTimeout(5_000) { shown.receive() }.people.single().id

            h.people.commands.rename(group, DisplayName.parse("Asha"))

            assertEquals("Asha", withTimeout(5_000) { shown.receive() }.people.single().name)
            shown.cancel()
        }

    @Test
    fun `a group's photos are its person's once named, and theirs they merged into`() =
        runTest {
            val (h, timeline) = library(mapOf("a" to 8))
            val keys =
                h.catalog.db.peopleQueries
                    .allFaces()
                    .executeAsList()
                    .map { FaceKey.parse(it.face_key)!! }
            val asha = h.people.commands.newPerson(keys.take(3), DisplayName.parse("Asha"))
            h.people.commands.decide(asha, keys.drop(3), confirmed = false)
            h.regrouped()
            val group = h.peopleList().single { it.name == null }.id

            val ravi = assertIs<People.Undoable.Done>(h.people.commands.rename(group, DisplayName.parse("Ravi"))).id
            h.regrouped()
            assertIs<People.Undoable.Done>(h.people.commands.merge(asha, listOf(ravi)))
            h.regrouped()

            assertEquals(listOf(8L, 8L), listOf(group, ravi).map { timeline.count(ItemQuery.Person(it)) })
        }

    @Test
    fun `a regroup that started before a change doesn't overwrite it`() =
        runTest {
            val (h, _) = library(mapOf("a" to 8))
            val asha =
                assertIs<People.Undoable.Done>(
                    h.people.commands.rename(h.peopleList().single().id, DisplayName.parse("Asha")),
                ).id
            val started = h.people.regrouping.regroup()

            val face = FaceKey.parse(PeopleFaces(h.catalog.db, h.people.moves).ofPerson(asha).first().key)!!
            h.people.commands.decide(asha, listOf(face), confirmed = false)
            h.people.regrouping.commit(started)

            assertEquals(7, h.peopleList().single().photos)
        }

    @Test
    fun `a command and a regroup's commit both wait for the changes' lock`() =
        runTest {
            val (h, _) = library(mapOf("a" to 8))
            val group = h.peopleList().single().id
            val started = h.people.regrouping.regroup()

            val waiting =
                synchronized(h.people.regrouping) {
                    listOf(
                        thread { h.people.commands.rename(group, DisplayName.parse("Asha")) },
                        thread { h.people.regrouping.commit(started) },
                    ).onEach { it.join(200) }.also { assertTrue(it.all(Thread::isAlive)) }
                }

            waiting.forEach { it.join(5_000) }
            assertTrue(waiting.none(Thread::isAlive))
        }

    @Test
    fun `undoing the naming of a group puts the group back as it was`() =
        runTest {
            val (h, _) = library(mapOf("a" to 8))
            val group = h.peopleList().single().id

            val named = assertIs<People.Undoable.Done>(h.people.commands.rename(group, DisplayName.parse("Asha")))
            h.regrouped()
            h.people.commands.undo(named.undo)
            h.regrouped()

            assertTrue(
                h.choices.people
                    .folded()
                    .persons
                    .isEmpty(),
            )
            assertEquals(null to 8, h.peopleList().single().let { it.name to it.photos })
        }

    @Test
    fun `undoing the merge of a group into a person puts the group back`() =
        runTest {
            val (h, _) = library(mapOf("a" to 8))
            val keys =
                h.catalog.db.peopleQueries
                    .allFaces()
                    .executeAsList()
                    .map { FaceKey.parse(it.face_key)!! }
            val asha = h.people.commands.newPerson(keys.take(3), DisplayName.parse("Asha"))
            h.people.commands.decide(asha, keys.drop(3), confirmed = false)
            h.regrouped()
            val group = h.peopleList().single { it.name == null }.id

            val merged = assertIs<People.Undoable.Done>(h.people.commands.merge(asha, listOf(group)))
            h.regrouped()
            assertEquals(listOf(8), h.peopleList().map { it.photos })
            h.people.commands.undo(merged.undo)
            h.regrouped()

            assertEquals(
                setOf(asha),
                h.choices.people
                    .folded()
                    .persons.keys,
            )
            assertEquals(setOf(3 to "Asha", 5 to null), h.peopleList().map { it.photos to it.name }.toSet())
        }

    @Test
    fun `a rename after a person was made shows, and a face choice after it still regroups`() =
        runTest {
            val (h, _) = library(mapOf("a" to 8))
            val asha =
                assertIs<People.Undoable.Done>(
                    h.people.commands.rename(h.peopleList().single().id, DisplayName.parse("Asha")),
                ).id
            h.regrouped()

            h.people.commands.rename(asha, DisplayName.parse("Asha K"))
            h.regrouped()
            val renamed = h.peopleList().single()
            val face = FaceKey.parse(PeopleFaces(h.catalog.db, h.people.moves).ofPerson(asha).first().key)!!
            h.people.commands.decide(asha, listOf(face), confirmed = false)
            h.regrouped()

            assertEquals("Asha K" to 8, renamed.name to renamed.photos)
            assertEquals(7, h.peopleList().single { it.id == asha }.photos)
        }

    @Test
    fun `two edits to a group before it regroups make one person`() =
        runTest {
            val (h, _) = library(mapOf("a" to 8))
            val group = h.peopleList().single().id

            val first = assertIs<People.Undoable.Done>(h.people.commands.rename(group, DisplayName.parse("Asha"))).id
            val second = assertIs<People.Outcome.Done>(h.people.commands.setHidden(group, true)).id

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
            val (h, _) = library(mapOf("a" to 8, "b" to 8))
            val groups = h.peopleList().map { it.id }

            val merged = h.people.commands.merge(groups[0], groups.drop(1) + "6f1c0b2e-0000-4000-8000-00000000dead")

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
            val (h, _) = library(mapOf("a" to 8))
            val keys =
                h.catalog.db.peopleQueries
                    .allFaces()
                    .executeAsList()
                    .map { FaceKey.parse(it.face_key)!! }
            val asha = h.people.commands.newPerson(keys.take(3), DisplayName.parse("Asha"))
            h.people.commands.decide(asha, keys.drop(3), confirmed = false)
            h.regrouped()
            val group = h.peopleList().single { it.name == null }.id
            var writes = 0
            h.catalog.db.peopleQueries
                .persons()
                .addListener { writes++ }

            assertIs<People.Undoable.Done>(h.people.commands.merge(asha, listOf(group)))

            assertEquals(1, writes)
            assertEquals(listOf(8), h.peopleList().map { it.photos })
        }
}
