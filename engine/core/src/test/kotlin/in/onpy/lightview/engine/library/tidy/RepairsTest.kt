// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.tidy
import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.media.preview.FakeCodec
import `in`.onpy.lightview.engine.work.FakeWorkRequests
import `in`.onpy.lightview.engine.work.StageId
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RepairsTest {
    private val pipeline = PipelineHarness()

    private fun repair(kind: RepairKind) =
        pipeline.repairs().repair(setOf(pipeline.catalog.assetAt("a.jpg")!!.id), setOf(kind))

    @Test
    fun `refreshing details and the thumbnail reads nothing from the cloud`() =
        runBlocking {
            pipeline.indexed("a.jpg")
            val opens = pipeline.source.opens

            repair(RepairKind.Rederive)

            assertEquals(1, pipeline.readDetails().done)
            assertEquals(1, pipeline.deriveThumbnails().fromPreviews)
            assertEquals(opens, pipeline.source.opens)
        }

    @Test
    fun `a preview asked for again is downloaded once, then kept`() =
        runBlocking {
            pipeline.indexed("a.jpg")

            repair(RepairKind.PreviewAgain)

            val again = pipeline.fetchPreviews()
            assertEquals(1, again.done)
            assertTrue(again.bytesRead > 0)
            assertEquals(0, pipeline.fetchPreviews().done)
        }

    @Test
    fun `a preview asked for again that can't be made now keeps the one kept before`() =
        runBlocking {
            pipeline.indexed("a.jpg")
            (pipeline.codec as FakeCodec).decodes = false

            repair(RepairKind.PreviewAgain)
            assertEquals(1, pipeline.fetchPreviews().undecodable)

            val key = pipeline.contentKey("a.jpg")
            assertNull(pipeline.kept.master(key)?.failure)
            assertTrue(pipeline.files.master(key).isFile)
            assertEquals(
                "kept",
                pipeline.catalog.db.previewQueries
                    .stateOf(key)
                    .executeAsOne()
                    .master,
            )
        }

    @Test
    fun `a repair that touched an item asks the stages that own its data again`() =
        runBlocking {
            pipeline.indexed("a.jpg")
            val work = FakeWorkRequests()

            pipeline.repairs(work).repair(setOf(pipeline.catalog.assetAt("a.jpg")!!.id), setOf(RepairKind.Rederive))

            assertEquals(setOf(StageId.Details, StageId.Derive, StageId.Previews, StageId.Analysis), work.asked.toSet())
        }
}
