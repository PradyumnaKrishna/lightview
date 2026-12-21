// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work

import `in`.onpy.lightview.engine.IdleScheduler
import `in`.onpy.lightview.engine.common.MemoryPreference
import `in`.onpy.lightview.engine.testBasics
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.time.Clock
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals

class WorkRequestsTest {
    @Test
    fun `an analysis ask made before the loop collects still queues the job`() =
        runBlocking<Unit> {
            val queued = CompletableDeferred<RunOutcome>()
            val runs =
                object : IdleScheduler() {
                    override fun analysisAfter(
                        outcome: RunOutcome,
                        chargingOnly: Boolean,
                        now: Instant,
                        finishing: Int?,
                    ) {
                        queued.complete(outcome)
                    }
                }
            coroutineScope {
                val asks = LaneAsks(runs, { false }, this)
                asks.ask(StageId.Analysis)

                val basics = testBasics(Clock.systemUTC())
                val lanes =
                    Lanes(
                        emptyList(),
                        asks,
                        MemoryPreference(WorkPreferences(onMobile = emptySet())),
                        PipelineRequests(File.createTempFile("asks", ".json").apply { deleteOnExit() }),
                        { error("no stage looks") },
                        basics,
                    )
                WorkLoop(lanes, asks, runs, {}, basics, this)

                assertEquals(RunOutcome.More(StageId.Analysis), withTimeout(5_000) { queued.await() })
                coroutineContext.cancelChildren()
            }
        }

    @Test
    fun `an ask with the app away queues a background run, and with it in front none`() =
        runBlocking<Unit> {
            var queued = 0
            val runs =
                object : IdleScheduler() {
                    override fun runNow(delay: Duration) {
                        queued++
                    }
                }
            var inFront = true
            coroutineScope {
                val asks = LaneAsks(runs, { inFront }, this)
                asks.ask(StageId.Walk)
                inFront = false
                asks.ask(StageId.Walk)
            }

            assertEquals(1, queued)
        }
}
