// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.toKotlinDuration

/**
 * One [Lane]'s work as one loop: a run holds the lane ([hold]), takes the first stage with work the
 * [Gate] allows, runs it for at most [SLICE] (stopping within one file when time is up, the
 * gate closes, an earlier stage is asked for, another run takes its turn or a lane of higher priority
 * waits for the shared turn), then looks again from the first stage. Work lives in the stores, so a
 * stopped or killed run leaves it for the next.
 *
 * A stage that [StageId.alternates] takes the next slice whenever another stage ended one with more
 * left, so its work follows theirs (a preview, then its analysis); a stage asked for still goes first.
 *
 * A stage that ends a slice without [Slice.More] is set aside until asked for, its [Stage.later] or
 * [RECHECK], as its count may stay above zero and running it again would only spin; one that ended
 * [Slice.Done] also comes back once its count rises above what it left. An exception
 * from a stage becomes a [Slice.Problem] and holds it back with a doubling backoff across runs, so
 * one bug neither crashes the app nor takes every run's time.
 */
class Pipeline internal constructor(
    private val stages: List<Stage>,
    private val state: LaneState,
    private val context: Context,
    private val clock: Clock,
    private val awaitLimit: Duration = AWAIT_LIMIT,
    // An own lock ignores [state]'s lane, so a test may run stages of several lanes in one pipeline.
    private val hold: LaneHold = OwnLock(),
) {
    internal interface Context {
        fun rules(): Rules

        fun conditions(): Conditions

        fun failed(stage: StageId, e: Exception) {}

        /**
         * After each look at the stages. A stage whose count threw is passed as having work: what can't
         * be counted may not be done.
         */
        fun looked(states: List<StageState>, stalled: Set<StageId>, at: Instant) {}
    }

    private val lane = state.lane

    init {
        require(stages.zipWithNext().all { (a, b) -> a.id < b.id }) { "Stages run in StageId order, each once" }
        require(!hold.shared || stages.all { it.id.lane == lane }) { "A shared turn is taken for one lane" }
    }

    private val alternate = stages.firstOrNull { it.id.alternates }

    interface Progress {
        fun done(count: Int = 1)

        fun left(count: Int)

        companion object {
            val NONE: Progress =
                object : Progress {
                    override fun done(count: Int) = Unit

                    override fun left(count: Int) = Unit
                }
        }
    }

    interface Stage {
        val id: StageId

        /** Asked at every step of the loop, so it must be cheap. */
        suspend fun pending(): Pending?

        /** Asks [keepGoing] before each file and returns [Slice.More] once it is false. */
        suspend fun slice(keepGoing: () -> Boolean): Slice

        /** Reports in-memory progress during the slice so notifications count down between batches. */
        suspend fun slice(keepGoing: () -> Boolean, progress: Progress): Slice = slice(keepGoing)

        /** When work waiting out a backoff may be tried again. Asked with [pending], so it must be cheap. */
        suspend fun later(): Instant? = null

        /**
         * Why the stage holds itself back until its [later], kept across runs: a run outside a
         * [StageId.systemJob] stage's job shows it in place of [Wait.SystemJob]. Must be cheap.
         */
        fun resting(): Wait? = null

        fun movedOn() {}
    }

    enum class Turn {
        Skip,

        /**
         * Waits for a shared turn when its last look found work, so the holder knows a higher lane
         * wants it; with none found, returns that look without taking the turn: the open app's loops.
         */
        Queue,

        /**
         * Doesn't ask the holder to yield: a background run started while the app's cancelled run
         * finishes its file.
         */
        Await,

        /** The holder yields within one file: the user's own jobs. */
        Take,
    }

    /** [left] is null when the work can't be counted (folders to list). */
    data class Pending(val left: Int?)

    sealed interface Slice {
        data object Done : Slice

        data object More : Slice

        data class Waiting(val why: Wait) : Slice

        /** [passes] when trying later may work (a dropped connection). */
        data class Problem(val passes: Boolean, val note: String) : Slice
    }

    private val shown = MutableStateFlow(PipelineStatus(running = null, stages = emptyList()))

    val status: StateFlow<PipelineStatus> = shown.asStateFlow()

    @Volatile var busy: Boolean = false
        private set

    // Unknown until the first look, so a queued app loop takes its first turn to look.
    @Volatile private var lastLook: RunOutcome = stages.firstOrNull()?.let { RunOutcome.More(it.id) } ?: RunOutcome.Idle

    private val waiters = AtomicInteger()

    /**
     * [stalled]: its slice can't go on by itself (it waited, failed for good, or ended done with its count
     * unchanged), so the work it was let through for is over.
     */
    internal data class SetAside(
        val until: Instant,
        val wait: Wait? = null,
        val retry: Boolean = false,
        val left: Int? = null,
        val stalled: Boolean = false,
    )

    /**
     * For queuing a follow-up while a cancelled app run finishes its file. [Stage.later] is asked
     * afresh, as work asked for soon (choices after a change) may come after the loop's last look.
     */
    suspend fun left(): RunOutcome {
        state.earliest?.takeIf { state.asked }?.let { return RunOutcome.More(it) }
        val look = lastLook
        if (look !is RunOutcome.Idle && look !is RunOutcome.WaitFor) return look
        val later =
            stages.mapNotNull { stage ->
                try {
                    stage.later()?.let { stage.id to it }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // The loop reports a stage's failures; the follow-up goes without its time.
                    null
                }
            }
        return when {
            look is RunOutcome.WaitFor -> look.copy(later = look.later + later)
            later.isEmpty() -> look
            else -> RunOutcome.WaitFor(emptyMap(), later.toMap())
        }
    }

    /**
     * Anything asked for while the loop was ending is looked at before returning, or past [deadline]
     * ends the run as [RunOutcome.More]. Cancelling ends the run within one file.
     */
    suspend fun run(
        deadline: Instant,
        turn: Turn = Turn.Skip,
        systemJob: Boolean = false,
        appRun: Boolean = false,
        onSlice: (StageId, Slice) -> Unit = { _, _ -> },
    ): RunOutcome = run(deadline, turn, systemJob, appRun, setAside = null, onSlice)

    /** [setAside], when given, holds what the run sets aside, so a later run of the lane keeps it. */
    internal suspend fun run(
        deadline: Instant,
        turn: Turn,
        systemJob: Boolean,
        appRun: Boolean,
        setAside: MutableMap<StageId, SetAside>?,
        onSlice: (StageId, Slice) -> Unit,
    ): RunOutcome {
        when (turn) {
            Turn.Skip -> {
                if (!hold.tryTake(lane)) return RunOutcome.Busy
            }

            Turn.Queue -> {
                if (!hold.tryTake(lane)) {
                    val look = lastLook
                    if (!state.asked && !wantsTurn(look)) return look
                    hold.take(lane)
                }
            }

            Turn.Await -> {
                if (!takeWithin(minOf(awaitLimit, Duration.between(clock.instant(), deadline)))) {
                    // A shared turn is held by another lane of this process, which ends its run by
                    // itself: no frozen holder to come back for.
                    return if (hold.shared) lastLook else RunOutcome.Busy
                }
            }

            Turn.Take -> {
                waiters.incrementAndGet()
                try {
                    if (!takeWithin(Duration.between(clock.instant(), deadline))) return lastLook
                } finally {
                    waiters.decrementAndGet()
                }
            }
        }
        var outcome: RunOutcome
        while (true) {
            try {
                busy = true
                state.runStarted(appRun)
                outcome = loop(deadline, systemJob, setAside ?: mutableMapOf(), onSlice)
            } finally {
                state.runEnded()
                busy = false
                shown.update { it.copy(running = null) }
                stages.forEach(::moveOn)
                hold.release(lane)
            }
            if (!state.asked || outcome is RunOutcome.More) break
            if (!clock.instant().isBefore(deadline)) {
                // Asked for as the run ended past its deadline: ended as More, its follow-up
                // takes it, where Idle or WaitFor would queue nothing for it.
                state.earliest?.let { outcome = RunOutcome.More(it) }
                break
            }
            // Taken meanwhile, maybe by another lane, which won't see what was asked of this one.
            if (!hold.tryTake(lane)) {
                state.earliest?.let { outcome = RunOutcome.More(it) }
                break
            }
        }
        return outcome
    }

    private suspend fun loop(
        deadline: Instant,
        systemJob: Boolean,
        setAside: MutableMap<StageId, SetAside>,
        onSlice: (StageId, Slice) -> Unit,
    ): RunOutcome {
        val phone = { context.conditions().copy(systemJob = systemJob) }
        // Stages held back until a time: a run ending with them must come back then.
        val later = mutableMapOf<StageId, Instant>()
        var last: Stage? = null
        // The stage whose last slice ended with more left, for the stage that alternates.
        var unfinished: StageId? = null
        while (true) {
            // A cancelled run's slices end at once as More without suspending: without this
            // check the loop would take the same stage again forever, holding the pipeline.
            currentCoroutineContext().ensureActive()
            val askedNow = state.take()
            askedNow.forEach { setAside -= it }
            val rules = context.rules()
            val conditions = phone()
            val states = mutableListOf<StageState>()
            // Stages whose count threw: not in the status, but work as far as a grant goes.
            val uncounted = mutableListOf<StageState>()
            var next: Stage? = null
            var first: StageId? = null
            // Allowed now; those set aside too, as a follow-up takes them afresh.
            val readyIds = sortedSetOf<StageId>()
            later.clear()
            val now = clock.instant()
            setAside.values.removeIf { !it.until.isAfter(now) }
            for (stage in stages) {
                val holding = state.backoffUntil(stage.id)?.isAfter(now) == true
                val pending =
                    try {
                        stage.later()?.let { at ->
                            later[stage.id] = at
                            // Set aside, it comes back when its time comes; a time gone by
                            // brings back nothing, or a stage that leaves it so would spin.
                            val aside = setAside[stage.id]?.takeIf { at.isAfter(now) }
                            if (aside != null) setAside[stage.id] = aside.copy(until = minOf(aside.until, at))
                        }
                        stage.pending()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // Reported once per backoff, not at every step.
                        if (!holding) threw(stage.id, e, onSlice)
                        state.backoffUntil(stage.id)?.let { later[stage.id] = it }
                        uncounted += StageState(stage.id, null, Gate.waitFor(stage.id, conditions, rules))
                        null
                    } ?: continue
                // A stage done for now comes back once another stage gives it work; a count that stays put is stuck.
                setAside[stage.id]?.left?.let { if ((pending.left ?: 0) > it) setAside -= stage.id }
                if (holding) state.backoffUntil(stage.id)?.let { later[stage.id] = it }
                val wait =
                    when (val gate = Gate.waitFor(stage.id, conditions, rules)) {
                        null, Wait.SystemJob -> stage.resting() ?: gate
                        else -> gate
                    } ?: setAside[stage.id]?.wait
                states += StageState(stage.id, pending.left, wait)
                if (wait == null && !holding) {
                    if (first == null) first = stage.id
                    if (next == null && stage.id !in setAside) next = stage
                    readyIds += stage.id
                }
            }
            shown.value = PipelineStatus(running = null, stages = states)
            context.looked(states + uncounted, setAside.filterValues { it.stalled }.keys, now)
            val waits = states.mapNotNull { s -> s.waiting?.let { s.id to it } }.toMap()
            // A paused stage's backoff queues no job: resuming asks for the work again.
            later.keys.removeIf(rules::holds)
            val allPaused = states.isNotEmpty() && states.all { it.waiting is Wait.Paused }
            val ending =
                when {
                    allPaused -> RunOutcome.Paused(rules.pausedUntil)
                    setAside.values.any { it.retry } -> RunOutcome.Retry(waits, later.toMap())
                    waits.isNotEmpty() || later.isNotEmpty() -> RunOutcome.WaitFor(waits, later.toMap())
                    else -> RunOutcome.Idle
                }
            // Leaving now, stages set aside with work still want a run: a follow-up takes them afresh.
            lastLook = first?.let { RunOutcome.More(it, readyIds) } ?: ending
            if (next == null) return ending
            val alternateNow = alternate?.takeIf { askedNow.isEmpty() && unfinished != null && unfinished != it.id }
            if (alternateNow != null && alternateNow.id in readyIds && alternateNow.id !in setAside) next = alternateNow
            if (!clock.instant().isBefore(deadline) || waiters.get() > 0 || hold.outranked(lane)) {
                return RunOutcome.More(next.id, readyIds)
            }
            val stage = next
            val sliceEnd = minOf(deadline, clock.instant().plus(SLICE))
            val job = currentCoroutineContext()[Job]
            val keepGoing: () -> Boolean = {
                job?.isActive != false &&
                    clock.instant().isBefore(sliceEnd) &&
                    state.earliest.let { it == null || it >= stage.id } &&
                    waiters.get() == 0 &&
                    !hold.outranked(lane) &&
                    Gate.waitFor(stage.id, phone(), context.rules()) == null
            }
            if (last != null && last !== stage) moveOn(last)
            last = stage
            shown.update { it.copy(running = stage.id) }
            val lookedLeft = states.first { it.id == stage.id }.left
            val progress = progressFor(stage.id, lookedLeft)
            var doneLeft: Int? = null
            val slice =
                try {
                    stage.slice(keepGoing, progress).also {
                        state.ran(stage.id)
                        if (it == Slice.Done) doneLeft = stage.pending()?.left ?: 0
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    setAside[stage.id] = SetAside(clock.instant().plus(RECHECK), stalled = true)
                    threw(stage.id, e, onSlice)
                    continue
                }
            onSlice(stage.id, slice)
            unfinished = stage.id.takeIf { slice == Slice.More }
            if (slice != Slice.More) {
                // A failure that passes retries under its backoff; an uncounted stage done reads as none left.
                val stalled =
                    when (slice) {
                        is Slice.Problem -> !slice.passes
                        Slice.Done -> doneLeft == (lookedLeft ?: 0)
                        else -> true
                    }
                setAside[stage.id] =
                    SetAside(
                        clock.instant().plus(RECHECK),
                        wait = (slice as? Slice.Waiting)?.why,
                        retry = (slice as? Slice.Problem)?.passes == true,
                        left = doneLeft,
                        stalled = stalled,
                    )
            }
        }
    }

    private fun progressFor(id: StageId, initial: Int?): Progress {
        val remaining = AtomicReference(initial)
        return object : Progress {
            override fun done(count: Int) {
                if (count <= 0) return
                val next =
                    remaining.updateAndGet { current ->
                        current?.let { (it - count).coerceAtLeast(0) }
                    } ?: return
                publishLeft(id, next)
            }

            override fun left(count: Int) {
                val clamped = count.coerceAtLeast(0)
                if (remaining.getAndSet(clamped) == clamped) return
                publishLeft(id, clamped)
            }
        }
    }

    private fun publishLeft(id: StageId, left: Int) {
        shown.update { status ->
            if (status.running != id) {
                status
            } else {
                status.copy(stages = status.stages.map { if (it.id == id) it.copy(left = left) else it })
            }
        }
    }

    // A timeout landing as the turn is taken would return null and leak it: the flag says.
    private suspend fun takeWithin(wait: Duration): Boolean {
        var taken = false
        withTimeoutOrNull(wait.toKotlinDuration()) {
            hold.take(lane)
            taken = true
        }
        return taken
    }

    // Waiting only on what has since passed (Wi-Fi back, the charger in, a time come) counts as work.
    private fun wantsTurn(look: RunOutcome): Boolean =
        when (look) {
            is RunOutcome.More -> {
                true
            }

            is RunOutcome.WaitFor -> {
                val now = clock.instant()
                look.waits.keys.any { Gate.waitFor(it, context.conditions(), context.rules()) == null } ||
                    look.later.values.any { !it.isAfter(now) }
            }

            else -> {
                false
            }
        }

    private fun moveOn(stage: Stage) {
        try {
            stage.movedOn()
        } catch (e: Exception) {
            context.failed(stage.id, e)
        }
    }

    /** Notes only the exception's class, as its message may name the user's files. */
    private fun threw(id: StageId, e: Exception, onSlice: (StageId, Slice) -> Unit) {
        state.threw(id, clock.instant())
        context.failed(id, e)
        onSlice(id, Slice.Problem(passes = false, "failed: ${e.javaClass.simpleName}"))
    }

    companion object {
        val SLICE: Duration = Duration.ofSeconds(60)

        /** A stage set aside is looked at again this often, as its wait or failure may have passed. */
        val RECHECK: Duration = Duration.ofMinutes(5)

        val FAILED_BACKOFF: Duration = Duration.ofMinutes(5)

        val FAILED_BACKOFF_MOST: Duration = Duration.ofHours(6)

        /**
         * One file (a 32 MB pack takes about a minute on Wi-Fi) with room to spare, but short of
         * sitting in the foreground behind another run for its whole deadline.
         */
        val AWAIT_LIMIT: Duration = Duration.ofMinutes(2)
    }
}

sealed interface RunOutcome {
    data object Idle : RunOutcome

    /** @property ready every stage the gate allowed at that look, [next] among them. */
    data class More(val next: StageId, val ready: Set<StageId> = setOf(next)) : RunOutcome

    /** [later]: stages held back until a time, so a run comes back then, not at the next periodic run. */
    data class WaitFor(val waits: Map<StageId, Wait>, val later: Map<StageId, Instant> = emptyMap()) : RunOutcome

    /** Other stages' [waits] and [later] still stand: a retry of one doesn't stand in for their jobs. */
    data class Retry(val waits: Map<StageId, Wait> = emptyMap(), val later: Map<StageId, Instant> = emptyMap()) :
        RunOutcome

    data class Paused(val until: Instant?) : RunOutcome

    data object Busy : RunOutcome
}

data class StageState(val id: StageId, val left: Int?, val waiting: Wait?)

/**
 * @property running the one of [active] a single line shows: analysis only when nothing else runs.
 * @property active every lane's running stage.
 */
data class PipelineStatus(
    val running: StageId?,
    val stages: List<StageState>,
    val active: Set<StageId> = setOfNotNull(running),
) {
    /** As counted when its slice began, so it doesn't restart with each slice. */
    val runningLeft: Int? get() = left(running)

    fun left(stage: StageId?): Int? = stages.firstOrNull { it.id == stage }?.left
}

private const val BACKOFF_DOUBLINGS = 10

/** One lane's asks and backoffs, and whether the open app's own run holds it. */
internal class LaneState(val lane: Lane) {
    private val requested = AtomicReference<Set<StageId>>(emptySet())

    private val askedFlag = AtomicBoolean()

    private val failing = ConcurrentHashMap<StageId, Backoff>()

    /** Asked since the loop last looked: a run ending now runs again. */
    val asked: Boolean get() = askedFlag.get()

    val earliest: StageId? get() = requested.get().minOrNull()

    @Volatile var appRun = false
        private set

    /** Also ends the stage's backoff, so only a new throw holds it back. */
    fun request(stage: StageId) {
        failing.remove(stage)
        requested.updateAndGet { it + stage }
        askedFlag.set(true)
    }

    // The flag is cleared first: a request landing between the two writes keeps both.
    fun take(): Set<StageId> {
        askedFlag.set(false)
        return requested.getAndSet(emptySet())
    }

    fun backoffUntil(stage: StageId): Instant? = failing[stage]?.until

    fun threw(stage: StageId, now: Instant) {
        val times = (failing[stage]?.times ?: 0) + 1
        val wait = Pipeline.FAILED_BACKOFF.multipliedBy(1L shl (times - 1).coerceAtMost(BACKOFF_DOUBLINGS))
        failing[stage] = Backoff(times, now.plus(minOf(wait, Pipeline.FAILED_BACKOFF_MOST)))
    }

    fun ran(stage: StageId) {
        failing.remove(stage)
    }

    fun runStarted(appRun: Boolean) {
        this.appRun = appRun
    }

    fun runEnded() {
        appRun = false
    }

    private class Backoff(val times: Int, val until: Instant)
}
