// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.scan

import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.work.FakeWorkRequests
import `in`.onpy.lightview.engine.work.PipelineRequests
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class WalkStageTest {
    @TempDir
    lateinit var dir: File

    @Test
    fun `a walk that can't clear its ask still reports that files changed`() =
        runTest {
            val h = PipelineHarness()
            h.source.put("a.jpg")
            val requests = PipelineRequests(File(dir, "pipeline.json"))
            requests.update { it.copy(walkSince = h.clock.instant()) }
            // The next write of the asks fails.
            File(dir, "pipeline.json.new").mkdir()
            var changed: Boolean? = null
            val stage =
                WalkStage(
                    h.libraryWork(),
                    Scanner(h.catalog.db, h.clock),
                    Feed(h.catalog.db, h.clock),
                    requests,
                    FakeWorkRequests(),
                    h.clock,
                ) { changed = it }

            assertFailsWith<IOException> { stage.slice { true } }
            assertEquals(true, changed)
        }
}
