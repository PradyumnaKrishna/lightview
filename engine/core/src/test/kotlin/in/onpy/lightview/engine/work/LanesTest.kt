// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work
import `in`.onpy.lightview.engine.IdleScheduler
import `in`.onpy.lightview.engine.MutableClock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.time.Clock
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LanesTest {
    private val rules =
        Rules(paused = false, pausedUntil = null, onMobile = MobileData.entries.toSet())
    private var conditions =
        Conditions(
            signedIn = true,
            online = true,
            metered = false,
            power = Power.Charging,
            storageLow = false,
            budgetLeft = Long.MAX_VALUE,
            budgetResetsAt = Instant.EPOCH,
        )

    private val events = mutableListOf<String>()

    /** One item a slice, so the order of slices shows. */
    private inner class OneAtATime(override val id: StageId, var items: Int, val onItem: suspend () -> Unit = {}) :
        Pipeline.Stage {
        override suspend fun pending() = Pipeline.Pending(items).takeIf { items > 0 }

        override suspend fun slice(keepGoing: () -> Boolean): Pipeline.Slice {
            if (!keepGoing()) return Pipeline.Slice.More
            onItem()
            items--
            synchronized(events) { events += "$id" }
            return if (items > 0) Pipeline.Slice.More else Pipeline.Slice.Done
        }
    }

    @Test
    fun `a light lane runs while a lane taking turns holds the turn`() =
        runBlocking<Unit> {
            val previewing = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val previews =
                OneAtATime(StageId.Previews, 1) {
                    previewing.complete(Unit)
                    release.await()
                }
            coroutineScope {
                val lanes =
                    Lanes(
                        listOf(previews, OneAtATime(StageId.Derive, 1)),
                        LaneAsks(IdleScheduler(), { false }, this),
                        { rules },
                        { conditions },
                        Clock.systemUTC(),
                    )
                val media = async { lanes.pipelines.getValue(Lane.Media).run(Instant.MAX) }
                previewing.await()

                val indexing = lanes.pipelines.getValue(Lane.Indexing).run(Instant.MAX)

                assertEquals(RunOutcome.Idle, indexing)
                release.complete(Unit)
                media.await()
                coroutineContext.cancelChildren()
            }
            assertEquals(listOf("Derive", "Previews"), events)
        }

    @Test
    fun `in the open app, a lane whose wait has passed queues for the turn and outranks its holder`() =
        runBlocking<Unit> {
            val turns = Turns(Clock.systemUTC())
            conditions = conditions.copy(metered = true)
            val media =
                Pipeline(
                    listOf(OneAtATime(StageId.Previews, 1)),
                    LaneState(StageId.Previews.lane),
                    { rules.copy(onMobile = emptySet()) },
                    { conditions },
                    Clock.systemUTC(),
                    hold = turns,
                )
            media.run(Instant.MAX, Pipeline.Turn.Queue)
            turns.take(Lane.Backup)

            conditions = conditions.copy(metered = false)
            val queued = launch(start = CoroutineStart.UNDISPATCHED) { media.run(Instant.MAX, Pipeline.Turn.Queue) }

            assertTrue(turns.outranked(Lane.Backup))
            turns.release(Lane.Backup)
            queued.join()
            assertEquals(listOf("Previews"), events)
        }

    @Test
    fun `a higher lane waiting outranks the holder and takes the turn next`() =
        runBlocking<Unit> {
            val turns = Turns(Clock.systemUTC())
            turns.take(Lane.Backup)
            val media = launch(start = CoroutineStart.UNDISPATCHED) { turns.take(Lane.Media) }
            val tidy = launch(start = CoroutineStart.UNDISPATCHED) { turns.take(Lane.Tidy) }

            assertTrue(turns.outranked(Lane.Backup))
            turns.release(Lane.Backup)
            media.join()

            assertFalse(turns.tryTake(Lane.Backup))
            assertFalse(turns.outranked(Lane.Media))
            turns.release(Lane.Media)
            tidy.join()
            turns.release(Lane.Tidy)
        }

    @Test
    fun `a lane kept waiting a day goes before higher ones`() =
        runBlocking<Unit> {
            val clock = MutableClock()
            val turns = Turns(clock, starve = Duration.ofDays(1))
            turns.take(Lane.Media)
            val tidy = launch(start = CoroutineStart.UNDISPATCHED) { turns.take(Lane.Tidy) }
            clock.advance(Duration.ofDays(1).plusMinutes(1))

            assertTrue(turns.outranked(Lane.Media))
            val backup = launch(start = CoroutineStart.UNDISPATCHED) { turns.take(Lane.Backup) }
            turns.release(Lane.Media)
            tidy.join()

            assertFalse(turns.tryTake(Lane.Backup), "the starved lane holds the turn")
            assertFalse(turns.outranked(Lane.Tidy), "and keeps it until it lets go")
            turns.release(Lane.Tidy)
            backup.join()
            turns.release(Lane.Backup)
        }

    @Test
    fun `a waiter cancelled before its turn leaves no trace`() =
        runBlocking<Unit> {
            val turns = Turns(Clock.systemUTC())
            turns.take(Lane.Media)
            val backup = launch(start = CoroutineStart.UNDISPATCHED) { turns.take(Lane.Backup) }
            backup.cancelAndJoin()

            assertFalse(turns.outranked(Lane.Media))
            turns.release(Lane.Media)
            assertTrue(turns.tryTake(Lane.Tidy))
        }
}
