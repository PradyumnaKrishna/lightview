// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.tidy

import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.models.Component
import `in`.onpy.lightview.engine.models.FakeRuntime
import `in`.onpy.lightview.engine.models.installFake
import `in`.onpy.lightview.engine.smart.analysis.fakePlans
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class OrphansTest {
    private val h = PipelineHarness()
    private val db = h.catalog.db
    private val orphans get() = h.retention().orphans

    private suspend fun library() {
        h.models.installFake(fakePlans().packFor(Component.PhotoSearch))
        h.indexed("a.jpg", "b.jpg")
        h.analysis().slice { true }
    }

    /** As removing its folder does, with another folder of the library left. */
    private fun remove(locator: String) {
        val id =
            db.sourceObjectQueries
                .knownAt(h.catalog.sourceId, locator)
                .executeAsOne()
                .id
        db.assetQueries.deleteOfObjects(listOf(id))
        db.sourceObjectQueries.deleteAll(listOf(id))
    }

    private fun previews(vararg keys: String) =
        keys.filter {
            db.previewQueries
                .thumbnailsOf(listOf(it))
                .executeAsList()
                .isNotEmpty()
        }

    private fun analysed() = db.analysisQueries.analysisStateCount().executeAsOne()

    @Test
    fun `content no file holds leaves the catalog, and what files hold stays`() =
        runTest {
            library()
            val (a, b) = h.contentKey("a.jpg") to h.contentKey("b.jpg")
            assertFalse(orphans.any())
            remove("a.jpg")
            assertTrue(orphans.any())

            orphans.drop()

            assertFalse(orphans.any())
            assertEquals(listOf(b), previews(a, b))
            assertEquals(1, analysed())
            assertNotNull(h.kept.master(a))
        }

    @Test
    fun `content that comes back is neither downloaded nor analysed again`() =
        runTest {
            library()
            val a = h.contentKey("a.jpg")
            remove("a.jpg")
            orphans.drop()

            h.list()
            h.readDetails()
            val read = h.source.bytesRead
            h.fetchPreviews()
            val runtime = FakeRuntime()
            h.analysis(runtime).slice { true }

            assertEquals(a, h.contentKey("a.jpg"))
            assertEquals(read, h.source.bytesRead)
            assertEquals(0, runtime.encoded)
            assertEquals(2, analysed())
        }

    @Test
    fun `what archiving cleaned stays, so it isn't downloaded again`() =
        runTest {
            library()
            val a = h.contentKey("a.jpg")
            db.previewQueries.cleanArchived(listOf(a))
            remove("a.jpg")

            orphans.drop()

            assertEquals(listOf(a), db.previewQueries.cleanedContent().executeAsList())
        }

    @Test
    fun `nothing goes while a file isn't read yet, as it may hold the content`() =
        runTest {
            library()
            remove("a.jpg")
            h.list()

            orphans.drop()

            assertFalse(orphans.any())
            assertEquals(2, analysed())
        }
}
