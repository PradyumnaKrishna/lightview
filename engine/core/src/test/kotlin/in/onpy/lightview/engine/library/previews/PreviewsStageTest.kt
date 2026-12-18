// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.previews

import `in`.onpy.lightview.engine.FakeMediaSource
import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.work.Pipeline
import `in`.onpy.lightview.engine.work.PipelineRequests
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PreviewsStageTest {
    @TempDir
    lateinit var dir: File

    @Test
    fun `a folder whose sign-in expired leaves the next one fetched, and download previews now stays asked`() =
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
            val requests = PipelineRequests(File(dir, "pipeline.json"))
            requests.update { it.copy(previewsNow = true) }

            val slice = PreviewsStage(h.libraryWork(mapOf("second" to second)), h.masters(), requests).slice { true }

            assertEquals(Pipeline.Slice.Problem(passes = false, "previews: AuthExpired"), slice)
            val left =
                h.catalog.db.previewQueries
                    .pendingMasters(secondId, Long.MIN_VALUE, h.clock.millis(), 10)
            assertEquals(emptyList(), left.executeAsList())
            assertTrue(requests.get().previewsNow)
        }
}
