// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.previews

import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.source.FakeMediaSource
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.work.Pipeline
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class PreviewsStageTest {
    @Test
    fun `a folder whose sign-in expired leaves the next one fetched, and its own still counted`() =
        runTest {
            val h = PipelineHarness()
            val second = FakeMediaSource()
            val secondId = h.catalog.addFolder("second")
            h.source.put("a.jpg")
            second.put("b.jpg")
            h.list()
            h.readDetails()
            h.list(second, secondId)
            h.readDetails(second, sourceId = secondId)
            h.source.failingReads["a.jpg"] = SourceError.AuthExpired
            val stage = PreviewsStage(h.libraryWork(mapOf("second" to second)), h.masters())

            val slice = stage.slice { true }

            assertEquals(Pipeline.Slice.Problem(passes = false, "previews: AuthExpired"), slice)
            val left =
                h.catalog.db.previewQueries
                    .pendingMasters(secondId, Long.MIN_VALUE, h.clock.millis(), 10)
            assertEquals(emptyList(), left.executeAsList())
            assertNotNull(stage.pending())
        }
}
