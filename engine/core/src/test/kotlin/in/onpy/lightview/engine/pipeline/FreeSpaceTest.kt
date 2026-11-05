// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.pipeline

import `in`.onpy.lightview.engine.PipelineHarness
import kotlinx.coroutines.runBlocking
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FreeSpaceTest {
    private val pipeline = PipelineHarness()

    private suspend fun gone(of: PipelineHarness = pipeline) =
        of.maintenance().offers(RepairTarget.Library).filter { it.kind == RepairKind.GoneFiles }

    /** Three photos indexed; then [missing] goes from Drive and a complete walk notices. Returns its content key. */
    private suspend fun removed(missing: String): String {
        pipeline.indexed("a.jpg", "b.jpg", "c.jpg")
        val key = pipeline.contentKey(missing)
        pipeline.source.remove(missing)
        pipeline.list()
        return key
    }

    @Test
    fun `a rebuilt catalog that hasn't listed yet offers nothing to free`() =
        runBlocking {
            pipeline.indexed("a.jpg", "b.jpg", "c.jpg")

            assertEquals(emptyList(), gone(pipeline.rebuilt()))
        }

    @Test
    fun `a file removed from Drive is offered after 30 days, and freeing it keeps the rest`() =
        runBlocking<Unit> {
            val key = removed("a.jpg")
            assertEquals(emptyList(), gone(), "Drive's trash may still give it back")

            pipeline.clock.advance(Maintenance.GONE_FOR)
            val offer = gone().single()
            assertEquals(1, offer.files)
            assertTrue(offer.comesBackBytes > 0)

            pipeline.maintenance().run(RepairTarget.Library, setOf(RepairKind.GoneFiles))
            assertNull(pipeline.kept.master(key))
            assertFalse(pipeline.files.master(key).isFile)
            assertNotNull(pipeline.kept.master(pipeline.contentKey("b.jpg")))
        }

    @Test
    fun `a file moved elsewhere keeps its data, even before its new copy is read`() =
        runBlocking {
            pipeline.indexed("a.jpg", "b.jpg", "c.jpg")
            pipeline.source.move("a.jpg", "moved/a.jpg")
            pipeline.list()
            pipeline.clock.advance(Maintenance.GONE_FOR)

            assertEquals(emptyList(), gone(), "not read yet: it may be the same content")
            pipeline.readDetails()
            assertEquals(emptyList(), gone(), "read: the same content, under the same kept key")
        }

    @Test
    fun `freeing works after refreshing a thumbnail`() =
        runBlocking {
            removed("a.jpg")
            pipeline.maintenance().run(
                RepairTarget.Items(setOf(pipeline.catalog.assetAt("b.jpg")!!.id)),
                setOf(RepairKind.Rederive),
            )
            // Details due again for a file of the same size hold the offer back until read.
            pipeline.readDetails()
            pipeline.clock.advance(Duration.ofDays(31))

            assertEquals(1, pipeline.maintenance().run(RepairTarget.Library, setOf(RepairKind.GoneFiles)))
        }
}
