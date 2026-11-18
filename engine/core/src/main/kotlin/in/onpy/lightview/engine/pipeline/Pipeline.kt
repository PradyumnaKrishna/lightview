// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.pipeline

import `in`.onpy.lightview.engine.sync.IntentState
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.cancellation.CancellationException

/**
 * All background work as one loop: a run holds the pipeline, takes the first stage with work the
 * [Gate] allows, runs it for at most [sliceLength] (stopping within one file when time is up, the
 * gate closes, an earlier stage is asked for or another run takes its turn), then looks again from
 * the first stage. Work lives in the stores, so a stopped or killed run leaves it for the next.
 *
 * - **One thing at a time:** a run holds the pipeline; a second caller returns
 *   [RunOutcome.Busy] at once, and what it asked for ([request]) the running loop sees,
 *   unless it waits its turn (the user's own jobs): the run holding the pipeline then
 *   yields to it within one file.
 * - **Slices:** the loop takes the first stage that has work and that the [Gate] lets run,
 *   runs it for at most [sliceLength], then starts again from the first stage. A slice's
 *   `keepGoing`, asked before each file, turns false when the slice's time is up, the gate
 *   no longer lets the stage run (a pause, Wi-Fi lost, unplugged), an earlier stage was
 *   asked for ([request]), or a run waits its turn: the slice then stops within one file.
 * - **Work lives in the data:** each stage's [Stage.pending] is computed from the stores,
 *   so a run that stops (paused, out of time, killed) leaves its work where the next run
 *   finds it; resuming is asking for a run.
 *
 * A stage that ends a slice with nothing more it can do now ([Slice.Done]), or that found
 * a reason to wait or a problem, is set aside: its pending count may stay above zero (items
 * waiting out a backoff), and running it again would only spin. It is taken again when it is
 * asked for ([request]), when the time its [Stage.later] gave comes, or after [RECHECK], so a
 * run as long as the app is open (one run while it is in front) neither spins on it nor
 * leaves it behind.
 *
 * **A stage's bug stays its own.** An exception from a stage's [Stage.pending] or
 * [Stage.slice] (a bug, or a failure nothing classified) never leaves [run]: the stage
 * ends as a [Slice.Problem] that won't pass by trying again at once, later stages still
 * run, and the stage is held back for a while ([FAILED_BACKOFF], doubling up to
 * [FAILED_BACKOFF_MOST]) across runs, unless it is asked for ([request]), so one bug neither
 * crashes the app nor takes every run's time.
 *
 * @param stages one per [StageId] in use, in [StageId] order.
 * @param rules the user's settings as the gate reads them, read at each step.
 * @param conditions the phone's state, read at each step and before each file.
 * @param failed hears each exception a stage threw, for the log.
 * @param intents the user's asks not done yet ([IntentState]), read at each step for [status].
 */
class Pipeline(
    private val stages: List<Stage>,
    private val rules: () -> Rules,
    private val conditions: () -> Conditions,
    private val clock: Clock,
    private val sliceLength: Duration = SLICE,
    private val failed: (StageId, Exception) -> Unit = { _, _ -> },
    private val intents: () -> List<IntentState> = { emptyList() },
) {
    init {
        require(stages.zipWithNext().all { (a, b) -> a.id < b.id }) { "Stages run in StageId order, each once" }
    }

    /** One stage's work: what is left of it, and doing a slice of it. */
    interface Stage {
        val id: StageId

        /**
         * The stage's work now, from the stores: null when there is none, else how much is
         * left. Asked at every step of the loop, so it must be cheap.
         */
        suspend fun pending(): Pending?

        /**
         * Does some of the work: one file at a time, asking [keepGoing] before each and
         * stopping (with [Slice.More]) once it gives false. [progress] reports files done of
         * the slice's total, as it goes.
         */
        suspend fun slice(keepGoing: () -> Boolean, progress: (done: Int, total: Int) -> Unit): Slice

        /** When work waiting out a backoff may be tried again. Asked with [pending], so it must be cheap. */
        suspend fun later(): Instant? = null
    }

    /** A stage's work left: [left] items, or null when it can't be counted (folders to list). */
    data class Pending(val left: Int?)

    /** How a slice ended. */
    sealed interface Slice {
        data object Done : Slice

        /** Stopped with work left: its time ran out, or `keepGoing` gave false. */
        data object More : Slice

        data class Waiting(val why: Wait) : Slice

        /** Stopped by a failure; [passes] when trying later may work (a dropped connection). */
        data class Problem(val passes: Boolean, val note: String) : Slice
    }

    private val state = MutableStateFlow(PipelineStatus(running = null, stages = emptyList()))

    /** What the pipeline does now and what each stage with work waits for; as of the last step of a run. */
    val status: StateFlow<PipelineStatus> = state.asStateFlow()

    private val lock = Mutex()

    /** Whether a run holds the pipeline now: a run started now would be [RunOutcome.Busy] unless it waits its turn. */
    val busy: Boolean get() = lock.isLocked

    /** What a run ending at the loop's last step would have left; see [left]. */
    @Volatile private var lastLook: RunOutcome = RunOutcome.Idle

    /** Stages asked for since the loop last looked. */
    private val requested = AtomicReference<Set<StageId>>(emptySet())

    /** Asked since the loop last looked: a run ending now runs again. */
    private val asked = AtomicBoolean()

    /** Runs waiting their turn ([run]'s `waitTurn`): the run holding the pipeline yields to them. */
    private val waiters = AtomicInteger()

    /** Stages whose last try threw: how many times in a row, and until when they are held back. */
    private val failing = ConcurrentHashMap<StageId, Backoff>()

    private class Backoff(val times: Int, val until: Instant)

    /**
     * A stage set aside in a run until [until], with the [wait] its slice found, or [retry]
     * when it stopped on a problem that may pass.
     */
    private data class SetAside(val until: Instant, val wait: Wait? = null, val retry: Boolean = false)

    /**
     * Asks for [stage]'s work to be looked at: its stores changed (choices made, a walk asked
     * for, sync turned on). A running slice of a later stage yields to it within one file.
     * Starting a run, if none runs, is the caller's.
     */
    fun request(stage: StageId) {
        failing.remove(stage)
        requested.updateAndGet { it + stage }
        asked.set(true)
    }

    /**
     * For queuing a follow-up while a cancelled app run finishes its file. [Stage.later] is asked
     * afresh, as work asked for soon (choices after a change) may come after the loop's last look.
     */
    suspend fun left(): RunOutcome {
        requested
            .get()
            .minOrNull()
            ?.takeIf { asked.get() }
            ?.let { return RunOutcome.More(it) }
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
     * Runs the loop until nothing can run or [deadline]; [onSlice] hears how each slice ended
     * (for the run log). While another run holds the pipeline, returns [RunOutcome.Busy] at
     * once, or with [waitTurn] waits for it, and the run holding it ends within one file (as
     * [RunOutcome.More]). Anything asked for while the loop was ending is looked at before
     * returning, or, past [deadline], ends the run as [RunOutcome.More]. Cancelling the caller ends the run within one file, releasing the pipeline.
     */
    suspend fun run(
        deadline: Instant,
        waitTurn: Boolean = false,
        onSlice: (StageId, Slice) -> Unit = { _, _ -> },
    ): RunOutcome {
        if (waitTurn) {
            waiters.incrementAndGet()
            try {
                lock.lock()
            } finally {
                waiters.decrementAndGet()
            }
        } else if (!lock.tryLock()) {
            return RunOutcome.Busy
        }
        var outcome: RunOutcome
        while (true) {
            try {
                outcome = loop(deadline, onSlice)
            } finally {
                state.update { it.copy(running = null) }
                lock.unlock()
            }
            if (!asked.get() || outcome is RunOutcome.More || outcome is RunOutcome.Paused) break
            if (!clock.instant().isBefore(deadline)) {
                // Asked for as the run ended past its deadline: ended as More, its follow-up
                // takes it, where Idle or WaitFor would queue nothing for it.
                requested.get().minOrNull()?.let { outcome = RunOutcome.More(it) }
                break
            }
            // Taken by another meanwhile: it sees what was asked for.
            if (!lock.tryLock()) break
        }
        return outcome
    }

    private suspend fun loop(deadline: Instant, onSlice: (StageId, Slice) -> Unit): RunOutcome {
        // Stages set aside (see the class), with the waits and problems their slices found.
        val settled = mutableMapOf<StageId, SetAside>()
        // Stages held back until a time: a run ending with them must come back then.
        val later = mutableMapOf<StageId, Instant>()
        while (true) {
            // A cancelled run's slices end at once as More without suspending: without this
            // check the loop would take the same stage again forever, holding the pipeline.
            currentCoroutineContext().ensureActive()
            asked.set(false)
            requested.getAndSet(emptySet()).forEach { settled -= it }
            val rules = rules()
            val conditions = conditions()
            val states = mutableListOf<StageState>()
            var next: Stage? = null
            var first: StageId? = null
            later.clear()
            val now = clock.instant()
            settled.values.removeIf { !it.until.isAfter(now) }
            for (stage in stages) {
                val holding = failing[stage.id]?.until?.isAfter(now) == true
                val pending =
                    try {
                        stage.later()?.let { at ->
                            later[stage.id] = at
                            // Set aside, it comes back when its time comes; a time gone by
                            // brings back nothing, or a stage that leaves it so would spin.
                            val aside = settled[stage.id]?.takeIf { at.isAfter(now) }
                            if (aside != null) settled[stage.id] = aside.copy(until = minOf(aside.until, at))
                        }
                        stage.pending()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // Reported once per backoff, not at every step.
                        if (!holding) threw(stage.id, e, onSlice)
                        failing[stage.id]?.let { later[stage.id] = it.until }
                        null
                    } ?: continue
                if (holding) failing[stage.id]?.let { later[stage.id] = it.until }
                val wait = Gate.waitFor(stage.id.needs, conditions, rules) ?: settled[stage.id]?.wait
                states += StageState(stage.id, pending.left, wait)
                if (wait == null && !holding) {
                    if (first == null) first = stage.id
                    if (next == null && stage.id !in settled) next = stage
                }
            }
            state.value = PipelineStatus(running = null, stages = states, intents = intents())
            val waits = states.mapNotNull { s -> s.waiting?.let { s.id to it } }.toMap()
            val ending =
                when {
                    rules.paused && states.isNotEmpty() -> RunOutcome.Paused(rules.pausedUntil)
                    settled.values.any { it.retry } -> RunOutcome.Retry
                    waits.isNotEmpty() || later.isNotEmpty() -> RunOutcome.WaitFor(waits, later.toMap())
                    else -> RunOutcome.Idle
                }
            // Leaving now, stages set aside with work still want a run: a follow-up takes them afresh.
            lastLook = first?.let { RunOutcome.More(it) } ?: ending
            if (next == null) return ending
            if (!clock.instant().isBefore(deadline) || waiters.get() > 0) return RunOutcome.More(next.id)
            val stage = next
            val sliceEnd = minOf(deadline, clock.instant().plus(sliceLength))
            val job = currentCoroutineContext()[Job]
            val keepGoing: () -> Boolean = {
                job?.isActive != false &&
                    clock.instant().isBefore(sliceEnd) &&
                    requested.get().none { it < stage.id } &&
                    waiters.get() == 0 &&
                    Gate.waitFor(stage.id.needs, conditions(), rules()) == null
            }
            val slice =
                try {
                    stage
                        .slice(keepGoing) { done, total ->
                            state.update { it.copy(running = Running(stage.id, done, total)) }
                        }.also { failing.remove(stage.id) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    settled[stage.id] = SetAside(clock.instant().plus(RECHECK))
                    threw(stage.id, e, onSlice)
                    continue
                }
            onSlice(stage.id, slice)
            if (slice != Slice.More) {
                settled[stage.id] =
                    SetAside(
                        clock.instant().plus(RECHECK),
                        wait = (slice as? Slice.Waiting)?.why,
                        retry = (slice as? Slice.Problem)?.passes == true,
                    )
            }
        }
    }

    /** Notes only the exception's class, as its message may name the user's files. */
    private fun threw(id: StageId, e: Exception, onSlice: (StageId, Slice) -> Unit) {
        val times = (failing[id]?.times ?: 0) + 1
        val wait = FAILED_BACKOFF.multipliedBy(1L shl (times - 1).coerceAtMost(BACKOFF_DOUBLINGS))
        failing[id] = Backoff(times, clock.instant().plus(minOf(wait, FAILED_BACKOFF_MOST)))
        failed(id, e)
        onSlice(id, Slice.Problem(passes = false, "failed: ${e.javaClass.simpleName}"))
    }

    companion object {
        /** A slice's longest run before the loop looks again from the first stage. */
        val SLICE: Duration = Duration.ofSeconds(60)

        /** A stage set aside is looked at again this often, as its wait or failure may have passed. */
        val RECHECK: Duration = Duration.ofMinutes(5)

        /** How long a stage that threw is held back the first time; doubled each time in a row. */
        val FAILED_BACKOFF: Duration = Duration.ofMinutes(5)

        /** The longest a stage that keeps throwing is held back between tries. */
        val FAILED_BACKOFF_MOST: Duration = Duration.ofHours(6)

        private const val BACKOFF_DOUBLINGS = 10
    }
}

/** How a [Pipeline.run] ended. */
sealed interface RunOutcome {
    data object Idle : RunOutcome

    data class More(val next: StageId) : RunOutcome

    /** [later]: stages held back until a time, so a run comes back then, not at the next periodic run. */
    data class WaitFor(val waits: Map<StageId, Wait>, val later: Map<StageId, Instant> = emptyMap()) : RunOutcome

    /** A stage failed for a reason that may pass: try again after a while. */
    data object Retry : RunOutcome

    /** The user paused background work, until [until] or until they resume. */
    data class Paused(val until: Instant?) : RunOutcome

    data object Busy : RunOutcome
}

/** The stage running now: [done] of [total] in its slice. */
data class Running(val stage: StageId, val done: Int, val total: Int)

/** A stage with work: [left] items (null when uncounted), and what it waits for, if anything. */
data class StageState(val id: StageId, val left: Int?, val waiting: Wait?)

/**
 * What the pipeline is doing: the stage [running], if any, every stage with work
 * ([stages], in order) with what holds it, and the user's asks it hasn't done yet
 * ([intents]: a device being removed, a new recovery key not yet published).
 */
data class PipelineStatus(
    val running: Running?,
    val stages: List<StageState>,
    val intents: List<IntentState> = emptyList(),
)
