// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.pipeline

import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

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

        assertEquals(listOf(true), assertIs<Next.FollowUps>(onlyUpload).runs.map { it.charging })
        assertEquals(listOf(false), assertIs<Next.FollowUps>(alsoPreviews).runs.map { it.charging })
    }

    @Test
    fun `waits for the charger and for the daily limit never give a follow-up that starts at once`() {
        val now = Instant.EPOCH
        val next =
            nextRequest(
                RunOutcome.WaitFor(
                    mapOf(
                        StageId.Details to Wait.DailyLimit(now.plus(Duration.ofHours(5))),
                        StageId.Previews to Wait.Charger,
                    ),
                ),
                rules.copy(previewsWhileCharging = true),
                now,
            )

        val runs = assertIs<Next.FollowUps>(next).runs
        assertTrue(runs.none { !it.charging && it.delay.isZero }, "$runs")
    }

    @Test
    fun `a run that found the pipeline busy comes back after a while`() {
        val next = nextRequest(RunOutcome.Busy, rules, Instant.EPOCH)

        assertTrue(assertIs<Next.FollowUps>(next).runs.single().delay > Duration.ZERO)
    }

    @Test
    fun `a run that may pass comes back after the backoff under the light network`() {
        val next = nextRequest(RunOutcome.Retry, rules, Instant.EPOCH)

        assertEquals(listOf(FollowUp(FollowNetwork.Connected, false, RETRY_AFTER)), assertIs<Next.FollowUps>(next).runs)
    }
}
