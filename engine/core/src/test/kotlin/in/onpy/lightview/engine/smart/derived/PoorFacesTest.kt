// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.derived

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.data.db.openDerived
import `in`.onpy.lightview.engine.facesOf
import `in`.onpy.lightview.engine.models.Component
import `in`.onpy.lightview.engine.models.FakePixelDecoder
import `in`.onpy.lightview.engine.models.FakeRuntime
import `in`.onpy.lightview.engine.models.installFake
import `in`.onpy.lightview.engine.smart.analysis.FakeFaces
import `in`.onpy.lightview.engine.smart.analysis.fakePlans
import `in`.onpy.lightview.engine.smart.people.FaceGraph
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PoorFacesTest {
    private val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
    private val h = PipelineHarness(derived = openDerived(driver))
    private val q = h.derived.derivedQueries

    /** Each photo has one face of the same person, half as wide as the [side] its preview is decoded at. */
    private suspend fun analysed(side: Int) {
        h.indexed("a.jpg", "b.jpg", "c.jpg")
        h.models.installFake(fakePlans().packFor(Component.People))
        val fake = FakeFaces()
        val one = fake.person()
        var id = 0L
        val runtime = FakeRuntime().apply { faceIn = { fake.face(++id, one) } }
        h.analysis(runtime, FakePixelDecoder(side)).slice { true }
    }

    private fun embedded(): List<Long> = comparer().let { q.vectorIds(it).executeAsList() }

    private fun neighbours(): Map<Long, FaceGraph.Near> =
        q.nearLists(comparer()).executeAsList().associate { it.face_id to FaceGraph.Near.decode(it.near) }

    private fun comparer() = checkNotNull(h.store.activeComparer()).value

    @Test
    fun `a poor face keeps its box and its vector's length, with no vector and no neighbours`() =
        runTest {
            analysed(side = 8)

            assertEquals(1, h.facesOf(h.contentKey("a.jpg")).size)
            assertTrue(h.store.faceRows().all { it.quality.norm != null })
            assertEquals(emptyList(), embedded())
            assertEquals(emptyMap(), neighbours())
        }

    @Test
    fun `a photo with only poor faces lacks nothing to switch comparers`() =
        runTest {
            analysed(side = 8)

            assertEquals(0, h.store.facesLacking(checkNotNull(h.store.activeComparer())))
        }

    @Test
    fun `a photo with only poor faces still refreshes People`() =
        runTest {
            val before = h.store.facesChanges.value

            analysed(side = 8)

            assertTrue(h.store.facesChanges.value > before)
        }

    @Test
    fun `poor faces' vectors from before go, out of others' neighbours too, and the rest of the face stays`() =
        runTest {
            analysed(side = 256)
            val before = h.store.faceRows()
            val poor = before.first().id
            // As 0.9.3 left it: too small, with a vector all the same.
            driver.execute(null, "UPDATE face SET size = 20 WHERE id = $poor", 0)
            assertTrue(neighbours().values.any { poor in it.ids })
            assertTrue(h.store.poorVectors.any())

            h.store.poorVectors.drop()

            assertFalse(h.store.poorVectors.any())
            assertEquals(before.map { it.id } - poor, embedded())
            assertEquals(embedded().toSet(), neighbours().keys)
            assertTrue(neighbours().values.none { poor in it.ids })
            val kept = h.store.faceRows().first { it.id == poor }
            assertEquals(before.first().quality.copy(size = 20), kept.quality)
        }

    @Test
    fun `a photo forgotten takes its faces' groups`() =
        runTest {
            analysed(side = 256)
            val key = h.contentKey("a.jpg")
            val face = h.facesOf(key).single().id
            q.putGroup(face, 1)

            h.store.forget(listOf(key))

            assertNull(q.groups().executeAsList().firstOrNull { it.face_id == face })
        }
}
