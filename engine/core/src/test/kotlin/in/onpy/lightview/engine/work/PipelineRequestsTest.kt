// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work
import java.io.File
import java.nio.file.Files
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals

class PipelineRequestsTest {
    private val file = File(Files.createTempDirectory("requests").toFile(), "pipeline.json")

    @Test
    fun `asks survive the process, and a write cut short leaves the last one`() {
        val at = Instant.ofEpochMilli(1_000)
        val asks =
            Asks(
                walkSince = at,
                choicesAt = at,
                mobileOnce = MobileGrant(setOf(MobileData.Previews), at, at.plusSeconds(60)),
                pauseOnce = PauseGrant(setOf(StageId.Walk, StageId.Derive), at, at.plusSeconds(60)),
            )
        PipelineRequests(file).update { asks }
        File(file.path + ".new").writeText("{\"walkSince\":")

        assertEquals(asks, PipelineRequests(file).get())
    }
}
