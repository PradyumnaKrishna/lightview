// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work
import `in`.onpy.lightview.engine.MutableClock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

class PipelineTest {
    private var rules =
        Rules(
            paused = false,
            pausedUntil = null,
            onMobile = MobileData.entries.toSet(),
            power = mapOf(StageId.Analysis to Power.Charging),
        )
    private val conditions =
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

    // Its lane goes unused: each test's pipeline holds its own lock.
    private val state = LaneState(Lane.Sync)

    private open inner class Items(
        override val id: StageId,
        var items: Int,
        val onItem: suspend (left: Int) -> Unit = {},
    ) : Pipeline.Stage {
        override suspend fun pending() = Pipeline.Pending(items).takeIf { items > 0 }

        override suspend fun slice(keepGoing: () -> Boolean): Pipeline.Slice {
            while (items > 0) {
                if (!keepGoing()) return Pipeline.Slice.More
                items--
                events += "$id"
                onItem(items)
            }
            return Pipeline.Slice.Done
        }
    }

    private inner class Heard(id: StageId, items: Int, onItem: suspend (left: Int) -> Unit = {}) :
        Items(id, items, onItem) {
        override fun movedOn() {
            events += "$id moved on"
        }
    }

    /** One item a slice, so the order of slices shows. */
    private inner class OnePerSlice(override val id: StageId, var items: Int) : Pipeline.Stage {
        override suspend fun pending() = Pipeline.Pending(items).takeIf { items > 0 }

        override suspend fun slice(keepGoing: () -> Boolean): Pipeline.Slice {
            items--
            events += "$id"
            return if (items > 0) Pipeline.Slice.More else Pipeline.Slice.Done
        }
    }

    @Test
    fun `analysis takes a slice after each of the previews', so a preview's analysis follows it`() =
        runBlocking<Unit> {
            pipeline(OnePerSlice(StageId.Previews, 2), OnePerSlice(StageId.Analysis, 2)).run(forever, systemJob = true)

            assertEquals(listOf("Previews", "Analysis", "Previews", "Analysis"), events)
        }

    private fun pipeline(vararg stages: Pipeline.Stage) =
        Pipeline(stages.toList(), state, testContext({ rules }, { conditions }), Clock.systemUTC())

    private val forever = Instant.MAX

    @Test
    fun `a stage that will retry still leaves analysis its job`() =
        runBlocking<Unit> {
            val offline =
                object : Pipeline.Stage {
                    override val id = StageId.Walk

                    override suspend fun pending() = Pipeline.Pending(null)

                    override suspend fun slice(keepGoing: () -> Boolean) =
                        Pipeline.Slice.Problem(passes = true, note = "walk: Offline")
                }

            val outcome = pipeline(offline, Items(StageId.Analysis, 3)).run(Instant.MAX)

            assertEquals(Duration.ZERO, jobDelay(StageId.Analysis, outcome, Instant.EPOCH))
        }

    @Test
    fun `stages tell the open app's own run from a background run`() =
        runBlocking<Unit> {
            lateinit var pipeline: Pipeline
            val seen = mutableListOf<Boolean>()
            val walk = Items(StageId.Walk, 1) { seen += state.appRun }
            pipeline = pipeline(walk)

            pipeline.run(forever, appRun = true)
            walk.items = 1
            pipeline.run(forever)

            assertEquals(listOf(true, false), seen)
        }

    @Test
    fun `the open app's run leaves analysis to its job, which runs it`() =
        runBlocking<Unit> {
            val analysis = Items(StageId.Analysis, 1)
            val pipeline = pipeline(analysis)

            val app = pipeline.run(forever, appRun = true)
            val job = pipeline.run(forever, systemJob = true)

            assertEquals(RunOutcome.WaitFor(mapOf(StageId.Analysis to Wait.SystemJob)), app)
            assertEquals(RunOutcome.Idle, job)
        }

    @Test
    fun `a cancelled run ends promptly and releases the pipeline`() =
        runBlocking<Unit> {
            val started = CompletableDeferred<Unit>()
            // Its slices stop with More without suspending, as a stage's file loop does.
            val spinning =
                object : Pipeline.Stage {
                    override val id = StageId.Details

                    override suspend fun pending() = Pipeline.Pending(1)

                    override suspend fun slice(keepGoing: () -> Boolean): Pipeline.Slice {
                        started.complete(Unit)
                        while (keepGoing()) Thread.onSpinWait()
                        return Pipeline.Slice.More
                    }
                }
            val pipeline = pipeline(spinning)
            // Outside runBlocking's scope, so a run that never ends fails the test rather than hanging it.
            val run = CoroutineScope(Dispatchers.Default).launch { pipeline.run(forever) }
            started.await()

            run.cancel()
            withTimeout(5_000) { run.join() }

            assertIs<RunOutcome.More>(pipeline.run(Instant.now()))
        }

    @Test
    fun `while a stage runs, the status names it with what is left of its work, not of a slice`() =
        runBlocking<Unit> {
            lateinit var pipeline: Pipeline
            val seen = mutableListOf<Pair<StageId?, Int?>>()
            val details =
                Items(StageId.Details, 3) {
                    seen += pipeline.status.value.let { it.running to it.runningLeft }
                    // Asking for an earlier stage ends the slice: the next starts with 2 left.
                    if (it == 2) state.request(StageId.Choices)
                }
            pipeline = pipeline(Items(StageId.Choices, 0), details)

            pipeline.run(forever)

            assertEquals(
                listOf<Pair<StageId?, Int?>>(StageId.Details to 3, StageId.Details to 2, StageId.Details to 2),
                seen,
            )
        }

    @Test
    fun `a stage hears the pipeline move on when another stage's slice comes between its own`() =
        runBlocking<Unit> {
            lateinit var pipeline: Pipeline
            val choices = Heard(StageId.Choices, 0)
            val details =
                Heard(StageId.Details, 3) {
                    if (it == 2) {
                        choices.items = 1
                        state.request(StageId.Choices)
                    }
                }
            pipeline = pipeline(choices, details)

            pipeline.run(forever)

            assertEquals(
                listOf("Details", "Details moved on", "Choices", "Choices moved on", "Details"),
                events.take(5),
            )
        }

    @Test
    fun `two runs never do slices at once`() =
        runBlocking(Dispatchers.Default) {
            val active = AtomicInteger()
            val most = AtomicInteger()
            val stage =
                Items(StageId.Details, 200) {
                    most.accumulateAndGet(active.incrementAndGet(), ::maxOf)
                    yield()
                    active.decrementAndGet()
                }
            val pipeline = pipeline(stage)

            List(4) { async { pipeline.run(forever) } }.awaitAll()

            assertEquals(1, most.get())
            assertEquals(0, stage.items)
        }

    @Test
    fun `a request for an earlier stage yields the running slice within one file`() =
        runBlocking {
            val choices = Items(StageId.Choices, 0)
            lateinit var pipeline: Pipeline
            val previews =
                Items(StageId.Previews, 4) { left ->
                    if (left == 2) {
                        choices.items = 1
                        state.request(StageId.Choices)
                    }
                }
            pipeline = pipeline(choices, previews)

            pipeline.run(forever)

            assertEquals(listOf("Previews", "Previews", "Choices", "Previews", "Previews"), events)
        }

    @Test
    fun `a request as a run ends past its deadline ends the run as More`() =
        runBlocking {
            val choices = Items(StageId.Choices, 0)
            lateinit var pipeline: Pipeline
            val details =
                object : Pipeline.Stage {
                    override val id = StageId.Details

                    override suspend fun pending(): Pipeline.Pending? {
                        if (choices.items == 0) {
                            choices.items = 1
                            state.request(StageId.Choices)
                        }
                        return null
                    }

                    override suspend fun slice(keepGoing: () -> Boolean) = Pipeline.Slice.Done
                }
            pipeline = pipeline(choices, details)

            assertEquals(RunOutcome.More(StageId.Choices), pipeline.run(Instant.now().minusSeconds(1)))
        }

    @Test
    fun `a pause returns Paused, and a run after resuming finishes the work`() =
        runBlocking {
            val details = Items(StageId.Details, 3) { left -> if (left == 2) rules = rules.copy(paused = true) }
            val pipeline = pipeline(details)

            val paused = pipeline.run(forever)
            rules = rules.copy(paused = false)
            val resumed = pipeline.run(forever)

            assertIs<RunOutcome.Paused>(paused)
            assertEquals(RunOutcome.Idle, resumed)
            assertEquals(0, details.items)
        }

    @Test
    fun `a stage that throws doesn't stop the others, and is held back from the next run`() =
        runBlocking {
            var tries = 0
            val broken =
                object : Pipeline.Stage {
                    override val id = StageId.FetchDetails

                    override suspend fun pending() = Pipeline.Pending(1)

                    override suspend fun slice(keepGoing: () -> Boolean): Pipeline.Slice {
                        tries++
                        throw IllegalStateException("a bug")
                    }
                }
            val details = Items(StageId.Details, 2)
            val pipeline = pipeline(broken, details)

            pipeline.run(forever)
            details.items = 1
            pipeline.run(forever)

            assertEquals(0, details.items)
            assertEquals(1, tries)
        }

    @Test
    fun `a stage whose count throws keeps a grant for its kind alive`(): Unit =
        runBlocking {
            val uncountable =
                object : Pipeline.Stage {
                    override val id = StageId.Details

                    override suspend fun pending(): Pipeline.Pending = throw IllegalStateException("a bug")

                    override suspend fun slice(keepGoing: () -> Boolean): Pipeline.Slice = Pipeline.Slice.Done
                }
            val tapped = Instant.now().minusSeconds(60)
            var grant: MobileGrant? = MobileGrant(setOf(MobileData.Indexing), tapped, Instant.MAX)
            val pipeline =
                Pipeline(
                    listOf(uncountable),
                    state,
                    testContext({ rules }, { conditions }) { stages, _, at -> grant = grant?.after(stages, at) },
                    Clock.systemUTC(),
                )

            pipeline.run(forever)

            assertNotNull(grant)
        }

    @Test
    fun `a stage held back after it threw gets a follow-up when its backoff ends`() =
        runBlocking {
            val broken =
                object : Pipeline.Stage {
                    override val id = StageId.Choices

                    override suspend fun pending() = Pipeline.Pending(1)

                    override suspend fun slice(keepGoing: () -> Boolean): Pipeline.Slice =
                        throw IllegalStateException("a bug")
                }
            val now = Instant.now()

            val next = nextRequest(listOf(pipeline(broken).run(forever)), rules, now)

            val run = assertIs<Next.FollowUps>(next).runs.single()
            assertEquals(Pipeline.FAILED_BACKOFF.toMinutes(), run.delay.plusSeconds(30).toMinutes())
        }

    @Test
    fun `a run that waits its turn gets the pipeline from the run holding it`() =
        runBlocking(Dispatchers.Default) {
            val started = CompletableDeferred<Unit>()
            val details =
                Items(StageId.Details, 1_000) {
                    started.complete(Unit)
                    delay(1)
                }
            val pipeline = pipeline(details)

            val app = async { pipeline.run(forever) }
            started.await()
            val owner = pipeline.run(forever, Pipeline.Turn.Take)

            assertIs<RunOutcome.More>(app.await())
            assertEquals(RunOutcome.Idle, owner)
        }

    @Test
    fun `a run that awaits the pipeline gets it once the run holding it ends, without making that run yield`() =
        runBlocking(Dispatchers.Default) {
            val started = CompletableDeferred<Unit>()
            val details =
                Items(StageId.Details, 50) {
                    started.complete(Unit)
                    delay(1)
                }
            val pipeline = pipeline(details)

            val holder = async { pipeline.run(forever) }
            started.await()
            val worker = pipeline.run(forever, Pipeline.Turn.Await)

            assertEquals(RunOutcome.Idle, holder.await())
            assertEquals(RunOutcome.Idle, worker)
        }

    @Test
    fun `a run that awaits the pipeline gives up as Busy after the await limit, well before its deadline`() =
        runBlocking(Dispatchers.Default) {
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val details =
                Items(StageId.Details, 1) {
                    started.complete(Unit)
                    release.await()
                }
            val pipeline =
                Pipeline(
                    listOf(details),
                    state,
                    testContext({ rules }, { conditions }),
                    Clock.systemUTC(),
                    awaitLimit = Duration.ofMillis(100),
                )
            val holder = async { pipeline.run(forever) }
            started.await()

            val worker = pipeline.run(forever, Pipeline.Turn.Await)

            release.complete(Unit)
            holder.await()
            assertEquals(RunOutcome.Busy, worker)
        }

    @Test
    fun `a stage whose later time comes during a run is taken again in that run`() =
        runBlocking {
            val clock = MutableClock()
            var dueAt: Instant? = null
            var syncs = 0
            // Synced once, then asked for again a few minutes on, as choices soon after a change.
            val choices =
                object : Pipeline.Stage {
                    override val id = StageId.Choices

                    override suspend fun pending() =
                        Pipeline.Pending(null).takeIf { syncs == 0 || dueAt?.isAfter(clock.instant()) == false }

                    override suspend fun later() = dueAt?.takeIf { it.isAfter(clock.instant()) }

                    override suspend fun slice(keepGoing: () -> Boolean): Pipeline.Slice {
                        syncs++
                        dueAt = null
                        return Pipeline.Slice.Done
                    }
                }
            val previews =
                Items(StageId.Previews, 10) { left ->
                    clock.advance(Duration.ofMinutes(1))
                    if (left == 8) dueAt = clock.instant().plus(Duration.ofMinutes(3))
                }
            val pipeline = Pipeline(listOf(choices, previews), state, testContext({ rules }, { conditions }), clock)

            pipeline.run(forever)

            assertEquals(2, syncs)
        }

    @Test
    fun `what is left while a slice is in flight gives a follow-up for its stage`() =
        runBlocking<Unit>(Dispatchers.Default) {
            val inFlight = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            val details =
                Items(StageId.Details, 2) {
                    inFlight.complete(Unit)
                    finish.await()
                }
            val pipeline = pipeline(details)
            val run = launch { pipeline.run(forever) }
            inFlight.await()

            val next = nextRequest(listOf(pipeline.left()), rules, Instant.now())

            finish.complete(Unit)
            run.join()
            assertIs<Next.FollowUps>(next)
        }

    @Test
    fun `what is left counts a stage's time asked for since the loop last looked`() =
        runBlocking<Unit> {
            var dueAt: Instant? = null
            val choices =
                object : Pipeline.Stage {
                    override val id = StageId.Choices

                    override suspend fun pending() = null

                    override suspend fun later() = dueAt

                    override suspend fun slice(keepGoing: () -> Boolean) = Pipeline.Slice.Done
                }
            val pipeline = pipeline(choices)
            pipeline.run(forever)
            dueAt = Instant.now().plusSeconds(5)

            assertIs<Next.FollowUps>(nextRequest(listOf(pipeline.left()), rules, Instant.now()))
        }

    @Test
    fun `progress updates runningLeft in memory before a slice finishes`() =
        runBlocking<Unit> {
            val seen = mutableListOf<Int?>()
            lateinit var p: Pipeline
            var remaining = 3
            val details =
                object : Pipeline.Stage {
                    override val id = StageId.Details

                    override suspend fun pending() = remaining.takeIf { it > 0 }?.let { Pipeline.Pending(it) }

                    override suspend fun slice(keepGoing: () -> Boolean) = slice(keepGoing, Pipeline.Progress.NONE)

                    override suspend fun slice(keepGoing: () -> Boolean, progress: Pipeline.Progress): Pipeline.Slice {
                        seen += p.status.value.runningLeft
                        progress.done()
                        seen += p.status.value.runningLeft
                        progress.done(2)
                        seen += p.status.value.runningLeft
                        remaining = 0
                        return Pipeline.Slice.Done
                    }
                }
            var deleting = true
            val keys =
                object : Pipeline.Stage {
                    override val id = StageId.Keys

                    override suspend fun pending() = Pipeline.Pending(null).takeIf { deleting }

                    override suspend fun slice(keepGoing: () -> Boolean) = slice(keepGoing, Pipeline.Progress.NONE)

                    override suspend fun slice(keepGoing: () -> Boolean, progress: Pipeline.Progress): Pipeline.Slice {
                        seen += p.status.value.runningLeft
                        progress.left(12)
                        seen += p.status.value.runningLeft
                        progress.left(7)
                        seen += p.status.value.runningLeft
                        deleting = false
                        return Pipeline.Slice.Done
                    }
                }
            p = pipeline(keys, details)

            p.run(forever)

            assertEquals(listOf(null, 12, 7, 3, 2, 0), seen)
        }
}
