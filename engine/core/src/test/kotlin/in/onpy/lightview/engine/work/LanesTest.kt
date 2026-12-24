// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work
import `in`.onpy.lightview.engine.IdleScheduler
import `in`.onpy.lightview.engine.MutableClock
import `in`.onpy.lightview.engine.common.MemoryPreference
import `in`.onpy.lightview.engine.testBasics
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import java.io.File
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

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
    private inner class OneAtATime(
        override val id: StageId,
        var items: Int,
        val onLook: () -> Unit = {},
        val onItem: suspend () -> Unit = {},
    ) : Pipeline.Stage {
        // The look first, so a look can change what is counted.
        override suspend fun pending(): Pipeline.Pending? {
            onLook()
            return Pipeline.Pending(items).takeIf { items > 0 }
        }

        override suspend fun slice(keepGoing: () -> Boolean): Pipeline.Slice {
            if (!keepGoing()) return Pipeline.Slice.More
            onItem()
            items--
            synchronized(events) { events += "$id" }
            return if (items > 0) Pipeline.Slice.More else Pipeline.Slice.Done
        }
    }

    // Ends each slice as done with its count left, as a stage whose files keep failing does.
    private class Unfinished(override val id: StageId) : Pipeline.Stage {
        var slices = 0

        override suspend fun pending() = Pipeline.Pending(1)

        override suspend fun slice(keepGoing: () -> Boolean): Pipeline.Slice {
            slices++
            return Pipeline.Slice.Done
        }
    }

    private val requests = PipelineRequests(File.createTempFile("asks", ".json").apply { deleteOnExit() })

    private fun CoroutineScope.lanes(
        vararg stages: Pipeline.Stage,
        prefs: WorkPreferences = WorkPreferences(onMobile = MobileData.entries.toSet()),
    ) = Lanes(
        stages.toList(),
        LaneAsks(IdleScheduler(), { false }, this),
        MemoryPreference(prefs),
        requests,
        { conditions },
        testBasics(Clock.systemUTC()),
    )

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
                val lanes = lanes(previews, OneAtATime(StageId.Derive, 1))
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
    fun `a lane that ended looks again after another lane's slice`() =
        runBlocking<Unit> {
            val mediaLooked = CompletableDeferred<Unit>()
            val media = OneAtATime(StageId.Previews, 0, onLook = { mediaLooked.complete(Unit) })
            val details =
                OneAtATime(StageId.Details, 1) {
                    mediaLooked.await()
                    media.items = 1
                }
            coroutineScope {
                val lanes = lanes(details, media)

                withTimeout(5.seconds) { lanes.run(Instant.MAX) }

                coroutineContext.cancelChildren()
            }
            assertEquals(listOf("Details", "Previews"), events)
        }

    @Test
    fun `a stage done earlier in the run takes each file another lane gives it later`() =
        runBlocking<Unit> {
            val previewed = Channel<Unit>(Channel.UNLIMITED)
            val media = OneAtATime(StageId.Previews, 1) { previewed.send(Unit) }
            val details =
                OneAtATime(StageId.Details, 2) {
                    previewed.receive()
                    media.items = 1
                }
            coroutineScope {
                val lanes = lanes(details, media)

                withTimeout(5.seconds) { lanes.run(Instant.MAX) }

                coroutineContext.cancelChildren()
            }
            assertEquals(listOf("Previews", "Details", "Previews", "Details", "Previews"), events)
        }

    @Test
    fun `a lane that yielded the turn goes on within the run`() =
        runBlocking<Unit> {
            val uploading = CompletableDeferred<Unit>()
            val media = OneAtATime(StageId.Previews, 0)
            val details =
                OneAtATime(StageId.Details, 1) {
                    uploading.await()
                    media.items = 1
                }
            // Holds the turn after its first file until a higher lane asks for it.
            val upload =
                object : Pipeline.Stage {
                    override val id = StageId.Upload
                    var items = 2

                    override suspend fun pending() = Pipeline.Pending(items).takeIf { items > 0 }

                    override suspend fun slice(keepGoing: () -> Boolean): Pipeline.Slice {
                        while (items > 0 && keepGoing()) {
                            items--
                            events += "Upload"
                            if (items == 1) {
                                uploading.complete(Unit)
                                while (keepGoing()) yield()
                            }
                        }
                        return if (items > 0) Pipeline.Slice.More else Pipeline.Slice.Done
                    }
                }
            coroutineScope {
                val lanes = lanes(details, media, upload)

                withTimeout(5.seconds) { lanes.run(Instant.MAX) }

                coroutineContext.cancelChildren()
            }
            assertEquals(listOf("Upload", "Details", "Previews", "Upload"), events)
        }

    @Test
    fun `work given while a done stage counts what it left is still taken`() =
        runBlocking<Unit> {
            val counted = CompletableDeferred<Unit>()
            var looks = 0
            lateinit var media: OneAtATime
            // Its second look is the count right after its slice: the other lane's file lands just before it.
            media =
                OneAtATime(StageId.Previews, 1, onLook = {
                    if (++looks == 2) {
                        media.items = 1
                        counted.complete(Unit)
                    }
                })
            val details = OneAtATime(StageId.Details, 1) { counted.await() }
            coroutineScope {
                val lanes = lanes(details, media)

                withTimeout(5.seconds) { lanes.run(Instant.MAX) }

                coroutineContext.cancelChildren()
            }
            assertEquals(listOf("Previews", "Details", "Previews"), events)
        }

    @Test
    fun `download previews now ends when a narrower scope leaves nothing while previews wait`() =
        runBlocking<Unit> {
            conditions = conditions.copy(metered = true)
            val previews = OneAtATime(StageId.Previews, 1)
            requests.update { it.copy(previewsNow = true) }
            coroutineScope {
                val media = lanes(previews, prefs = WorkPreferences(onMobile = emptySet())).pipelines[Lane.Media]!!

                media.run(Instant.MAX)
                assertTrue(requests.get().previewsNow)
                previews.items = 0
                media.run(Instant.MAX)

                coroutineContext.cancelChildren()
            }
            assertFalse(requests.get().previewsNow)
        }

    private val pausedPrefs = WorkPreferences(onMobile = MobileData.entries.toSet()).paused(null)

    private fun grant(vararg stages: StageId) =
        requests.update { it.copy(pauseOnce = PauseGrant.given(null, stages.toSet(), Instant.now().minusSeconds(1))) }

    private suspend fun runLanes(vararg stages: Pipeline.Stage) =
        coroutineScope {
            val lanes = lanes(*stages, prefs = pausedPrefs)
            withTimeout(5.seconds) { lanes.run(Instant.MAX) }
            coroutineContext.cancelChildren()
        }

    @Test
    fun `a granted stage runs while its lane's other stages stay paused`() =
        runBlocking<Unit> {
            grant(StageId.Walk)

            runLanes(OneAtATime(StageId.Derive, 1), OneAtATime(StageId.Walk, 1))

            assertEquals(listOf("Walk"), events)
            assertNull(requests.get().pauseOnce)
        }

    @Test
    fun `a paused run that did granted work reports it worked`() =
        runBlocking<Unit> {
            grant(StageId.Walk)
            val worked = AtomicBoolean()
            coroutineScope {
                val lanes = lanes(OneAtATime(StageId.Derive, 1), OneAtATime(StageId.Walk, 1), prefs = pausedPrefs)
                val asks = LaneAsks(IdleScheduler(), { false }, this)
                val loop = WorkLoop(lanes, asks, IdleScheduler(), {}, {}, testBasics(Clock.systemUTC()), this)

                withTimeout(5.seconds) {
                    loop.runInBackground(BackgroundRun(Instant.MAX, Pipeline.Turn.Skip), {}, worked) { _, _ -> }
                }

                coroutineContext.cancelChildren()
            }
            assertTrue(worked.get())
        }

    @Test
    fun `a granted stage that makes no progress ends its grant`() =
        runBlocking<Unit> {
            grant(StageId.Details)

            runLanes(Unfinished(StageId.Details))

            assertNull(requests.get().pauseOnce)
        }

    @Test
    fun `a granted stage whose slice fails for a moment keeps its grant`() =
        runBlocking<Unit> {
            grant(StageId.Walk, StageId.Details)
            val walk =
                object : Pipeline.Stage {
                    override val id = StageId.Walk

                    override suspend fun pending() = Pipeline.Pending(1)

                    override suspend fun slice(keepGoing: () -> Boolean) = Pipeline.Slice.Problem(true, "walk: Offline")
                }

            runLanes(walk)

            assertNotNull(requests.get().pauseOnce)
        }

    @Test
    fun `a granted later-lane stage runs after an earlier lane's granted slice gives it work, in one run`() =
        runBlocking<Unit> {
            grant(StageId.Details, StageId.Previews)
            val mediaLooked = CompletableDeferred<Unit>()
            val media = OneAtATime(StageId.Previews, 0, onLook = { mediaLooked.complete(Unit) })
            val details =
                OneAtATime(StageId.Details, 1) {
                    mediaLooked.await()
                    media.items = 1
                }

            runLanes(details, media, OneAtATime(StageId.Derive, 1), OneAtATime(StageId.Analysis, 1))

            assertEquals(listOf("Details", "Previews"), events)
        }

    @Test
    fun `two lanes whose stages never finish end one run`() =
        runBlocking<Unit> {
            val details = Unfinished(StageId.Details)
            val previews = Unfinished(StageId.Previews)
            coroutineScope {
                val lanes = lanes(details, previews)

                withTimeout(5.seconds) { lanes.run(Instant.MAX) }

                coroutineContext.cancelChildren()
            }
            // A wake brings each back at most once.
            assertTrue(maxOf(details.slices, previews.slices) <= 2)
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
                    testContext({ rules.copy(onMobile = emptySet()) }, { conditions }),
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
