// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.pipeline

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class FollowUpTest {
    private val rules =
        Rules(
            paused = false,
            pausedUntil = null,
            lightOnMobile = true,
            bulkOnMobile = false,
            previewsWhileCharging = false,
            backupsWhileCharging = true,
        )

    @Test
    fun `a follow-up waits for the charger only when only stages needing it wait`() {
        val onlyUpload = nextRequest(RunOutcome.WaitFor(mapOf(StageId.Upload to Wait.Charger)), rules, Instant.EPOCH)
        val alsoPreviews =
            nextRequest(
                RunOutcome.WaitFor(mapOf(StageId.Previews to Wait.Wifi, StageId.Upload to Wait.Charger)),
                rules,
                Instant.EPOCH,
            )

        assertEquals(true, assertIs<Next.FollowUp>(onlyUpload).charging)
        assertEquals(false, assertIs<Next.FollowUp>(alsoPreviews).charging)
    }
}
