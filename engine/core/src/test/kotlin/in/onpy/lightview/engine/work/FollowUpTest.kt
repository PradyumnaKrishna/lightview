// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work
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
            onMobile = MobileData.ON_BY_DEFAULT,
            power = mapOf(StageId.Upload to Power.Charging),
        )

    @Test
    fun `a follow-up waits for the charger only when only stages needing it wait`() {
        val onlyUpload =
            nextRequest(listOf(RunOutcome.WaitFor(mapOf(StageId.Upload to Wait.Charger))), rules, Instant.EPOCH)
        val alsoPreviews =
            nextRequest(
                listOf(RunOutcome.WaitFor(mapOf(StageId.Previews to Wait.Wifi, StageId.Upload to Wait.Charger))),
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
                listOf(
                    RunOutcome.WaitFor(
                        mapOf(
                            StageId.Details to Wait.DailyLimit(now.plus(Duration.ofHours(5))),
                            StageId.Previews to Wait.Charger,
                        ),
                    ),
                ),
                rules.copy(power = rules.power + (StageId.Previews to Power.Charging)),
                now,
            )

        val runs = assertIs<Next.FollowUps>(next).runs
        assertTrue(runs.none { !it.charging && it.delay.isZero }, "$runs")
    }

    @Test
    fun `lanes asking for runs alike get one, the soonest`() {
        val now = Instant.EPOCH
        val details = RunOutcome.More(StageId.Derive)
        val indexing = RunOutcome.WaitFor(emptyMap(), mapOf(StageId.Walk to now.plus(Duration.ofHours(6))))

        val runs = assertIs<Next.FollowUps>(nextRequest(listOf(details, indexing), rules, now)).runs

        assertEquals(listOf(Duration.ZERO), runs.map { it.delay })
    }

    @Test
    fun `a run that found the pipeline busy comes back after a while`() {
        val next = nextRequest(listOf(RunOutcome.Busy), rules, Instant.EPOCH)

        assertTrue(assertIs<Next.FollowUps>(next).runs.single().delay > Duration.ZERO)
    }

    @Test
    fun `a run that may pass comes back after the backoff on any network`() {
        val next = nextRequest(listOf(RunOutcome.Retry()), rules, Instant.EPOCH)

        assertEquals(
            listOf(FollowUp(FollowNetwork.Connected, false, RETRY_AFTER, failures = 1)),
            assertIs<Next.FollowUps>(next).runs,
        )
    }

    @Test
    fun `one lane failing holds back no other, and comes back ever later`() {
        val now = Instant.EPOCH
        val outcomes = listOf(RunOutcome.Retry(), RunOutcome.More(StageId.Previews))

        val first = assertIs<Next.FollowUps>(nextRequest(outcomes, rules, now)).runs
        val third = assertIs<Next.FollowUps>(nextRequest(outcomes, rules, now, failures = 2)).runs

        assertEquals(setOf(Duration.ZERO, RETRY_AFTER), first.map { it.delay }.toSet())
        assertEquals(setOf(Duration.ZERO, RETRY_AFTER.multipliedBy(4)), third.map { it.delay }.toSet())
        assertEquals(setOf(3), third.map { it.failures }.toSet())
    }

    @Test
    fun `a retry leaves its lane's other stages their own wait`() {
        val failed = RunOutcome.Retry(waits = mapOf(StageId.Previews to Wait.Wifi))
        val wifiOnly = rules.copy(onMobile = emptySet())

        val runs = assertIs<Next.FollowUps>(nextRequest(listOf(failed), wifiOnly, Instant.EPOCH)).runs

        assertEquals(setOf(FollowNetwork.Connected, FollowNetwork.Unmetered), runs.map { it.network }.toSet())
    }

    @Test
    fun `the user's own changes get a run of their own beside the previews'`() {
        val outcomes = listOf(RunOutcome.More(StageId.Choices), RunOutcome.More(StageId.Previews))

        val runs = assertIs<Next.FollowUps>(nextRequest(outcomes, rules, Instant.EPOCH)).runs

        assertEquals(listOf(true, false), runs.map { it.soon })
    }

    @Test
    fun `analysis is never a worker's follow-up, as it has a job of its own`() {
        val waiting = RunOutcome.WaitFor(mapOf(StageId.Analysis to Wait.SystemJob))

        assertEquals(Next.Nothing, nextRequest(listOf(waiting), rules, Instant.EPOCH))
        assertEquals(Next.Nothing, nextRequest(listOf(RunOutcome.More(StageId.Analysis)), rules, Instant.EPOCH))
    }

    @Test
    fun `analysis's own job starts at once while it has work it could do`() {
        val now = Instant.EPOCH
        val waiting = RunOutcome.WaitFor(mapOf(StageId.Analysis to Wait.SystemJob))

        assertEquals(Duration.ZERO, jobDelay(StageId.Analysis, RunOutcome.More(StageId.Analysis), now))
        assertEquals(Duration.ZERO, jobDelay(StageId.Analysis, waiting, now))
        assertEquals(BUSY_AGAIN, jobDelay(StageId.Analysis, RunOutcome.Busy, now))
        assertEquals(null, jobDelay(StageId.Analysis, RunOutcome.Idle, now))
    }

    @Test
    fun `a look from outside analysis's job leaves the job behind the stage's rest`() {
        val now = Instant.EPOCH
        val resting =
            RunOutcome.Retry(
                mapOf(StageId.Analysis to Wait.SystemJob),
                mapOf(StageId.Analysis to now.plus(Duration.ofMinutes(1))),
            )

        assertEquals(Duration.ofMinutes(1), jobDelay(StageId.Analysis, resting, now))
    }
}
