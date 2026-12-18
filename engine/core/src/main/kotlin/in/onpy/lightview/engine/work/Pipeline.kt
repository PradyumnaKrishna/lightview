// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work
import `in`.onpy.lightview.engine.backup.sync.state.IntentState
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
 * [Gate] allows, runs it for at most [sliceLength] (stopping within one file when time is up, the
 * gate closes, an earlier stage is asked for, another run takes its turn or a lane of higher priority
 * waits for the shared turn), then looks again from the first stage. Work lives in the stores, so a
 * stopped or killed run leaves it for the next.
 *
 * A stage that [StageId.alternates] takes the next slice whenever another stage ended one with more
 * left, so its work follows theirs (a preview, then its analysis); a stage asked for still goes first.
 *
 * A stage that ends a slice without [Slice.More] is set aside until asked for, its [Stage.later] or
 * [RECHECK], as its count may stay above zero and running it again would only spin. An exception
 * from a stage becomes a [Slice.Problem] and holds it back with a doubling backoff across runs, so
 * one bug neither crashes the app nor takes every run's time.
 *
 * @param looked a stage whose count threw is passed as having work: what can't be counted may not
 *   be done.
 */
class Pipeline(
    private val stages: List<Stage>,
    private val rules: () -> Rules,
    private val conditions: () -> Conditions,
    private val clock: Clock,
    private val sliceLength: Duration = SLICE,
    private val awaitLimit: Duration = AWAIT_LIMIT,
    private val failed: (StageId, Exception) -> Unit = { _, _ -> },
    private val intents: () -> List<IntentState> = { emptyList() },
    private val looked: (List<StageState>, Instant) -> Unit = { _, _ -> },
    private val hold: LaneHold = OwnLock(),
    // An own lock ignores it, so a test may run stages of several lanes in one pipeline.
    private val lane: Lane = stages.firstOrNull()?.id?.lane ?: Lane.Sync,
) {
    init {
        require(stages.zipWithNext().all { (a, b) -> a.id < b.id }) { "Stages run in StageId order, each once" }
        require(!hold.shared || stages.all { it.id.lane == lane }) { "A shared turn is taken for one lane" }
    }

    private val alternate = stages.firstOrNull { it.id.alternates }

    interface Stage {
        val id: StageId

        /** Asked at every step of the loop, so it must be cheap. */
        suspend fun pending(): Pending?

        /** Asks [keepGoing] before each file and returns [Slice.More] once it is false. */
        suspend fun slice(keepGoing: () -> Boolean): Slice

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

    private val state = MutableStateFlow(PipelineStatus(running = null, stages = emptyList()))

    val status: StateFlow<PipelineStatus> = state.asStateFlow()

    @Volatile var busy: Boolean = false
        private set

    /** Work the user need not watch (a walk due by age) waits for a run that isn't the app's own. */
    @Volatile var appRun: Boolean = false
        private set

    // Unknown until the first look, so a queued app loop takes its first turn to look.
    @Volatile private var lastLook: RunOutcome = stages.firstOrNull()?.let { RunOutcome.More(it.id) } ?: RunOutcome.Idle

    private val requested = AtomicReference<Set<StageId>>(emptySet())

    /** Asked since the loop last looked: a run ending now runs again. */
    private val asked = AtomicBoolean()

    private val waiters = AtomicInteger()

    private val failing = ConcurrentHashMap<StageId, Backoff>()

    private class Backoff(val times: Int, val until: Instant)

    private data class SetAside(val until: Instant, val wait: Wait? = null, val retry: Boolean = false)

    /** A running slice of a later stage yields within one file. Starting a run is the caller's job. */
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
     * Anything asked for while the loop was ending is looked at before returning, or past [deadline]
     * ends the run as [RunOutcome.More]. Cancelling ends the run within one file.
     */
    suspend fun run(
        deadline: Instant,
        turn: Turn = Turn.Skip,
        systemJob: Boolean = false,
        appRun: Boolean = false,
        onSlice: (StageId, Slice) -> Unit = { _, _ -> },
    ): RunOutcome {
        when (turn) {
            Turn.Skip -> {
                if (!hold.tryTake(lane)) return RunOutcome.Busy
            }

            Turn.Queue -> {
                if (!hold.tryTake(lane)) {
                    val look = lastLook
                    if (!asked.get() && !wantsTurn(look)) return look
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
                this.appRun = appRun
                outcome = loop(deadline, systemJob, onSlice)
            } finally {
                this.appRun = false
                busy = false
                state.update { it.copy(running = null) }
                stages.forEach(::moveOn)
                hold.release(lane)
            }
            if (!asked.get() || outcome is RunOutcome.More || outcome is RunOutcome.Paused) break
            if (!clock.instant().isBefore(deadline)) {
                // Asked for as the run ended past its deadline: ended as More, its follow-up
                // takes it, where Idle or WaitFor would queue nothing for it.
                requested.get().minOrNull()?.let { outcome = RunOutcome.More(it) }
                break
            }
            // Taken meanwhile, maybe by another lane, which won't see what was asked of this one.
            if (!hold.tryTake(lane)) {
                requested.get().minOrNull()?.let { outcome = RunOutcome.More(it) }
                break
            }
        }
        return outcome
    }

    private suspend fun loop(deadline: Instant, systemJob: Boolean, onSlice: (StageId, Slice) -> Unit): RunOutcome {
        val phone = { conditions().copy(systemJob = systemJob) }
        val settled = mutableMapOf<StageId, SetAside>()
        // Stages held back until a time: a run ending with them must come back then.
        val later = mutableMapOf<StageId, Instant>()
        var last: Stage? = null
        // The stage whose last slice ended with more left, for the stage that alternates.
        var unfinished: StageId? = null
        while (true) {
            // A cancelled run's slices end at once as More without suspending: without this
            // check the loop would take the same stage again forever, holding the pipeline.
            currentCoroutineContext().ensureActive()
            asked.set(false)
            val askedNow = requested.getAndSet(emptySet())
            askedNow.forEach { settled -= it }
            val rules = rules()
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
                        uncounted += StageState(stage.id, null, Gate.waitFor(stage.id, conditions, rules))
                        null
                    } ?: continue
                if (holding) failing[stage.id]?.let { later[stage.id] = it.until }
                val wait =
                    when (val gate = Gate.waitFor(stage.id, conditions, rules)) {
                        null, Wait.SystemJob -> stage.resting() ?: gate
                        else -> gate
                    } ?: settled[stage.id]?.wait
                states += StageState(stage.id, pending.left, wait)
                if (wait == null && !holding) {
                    if (first == null) first = stage.id
                    if (next == null && stage.id !in settled) next = stage
                    readyIds += stage.id
                }
            }
            state.value = PipelineStatus(running = null, stages = states, intents = intents())
            looked(states + uncounted, now)
            val waits = states.mapNotNull { s -> s.waiting?.let { s.id to it } }.toMap()
            val ending =
                when {
                    rules.paused && states.isNotEmpty() -> RunOutcome.Paused(rules.pausedUntil)
                    settled.values.any { it.retry } -> RunOutcome.Retry(waits, later.toMap())
                    waits.isNotEmpty() || later.isNotEmpty() -> RunOutcome.WaitFor(waits, later.toMap())
                    else -> RunOutcome.Idle
                }
            // Leaving now, stages set aside with work still want a run: a follow-up takes them afresh.
            lastLook = first?.let { RunOutcome.More(it, readyIds) } ?: ending
            if (next == null) return ending
            val alternateNow = alternate?.takeIf { askedNow.isEmpty() && unfinished != null && unfinished != it.id }
            if (alternateNow != null && alternateNow.id in readyIds && alternateNow.id !in settled) next = alternateNow
            if (!clock.instant().isBefore(deadline) || waiters.get() > 0 || hold.outranked(lane)) {
                return RunOutcome.More(next.id, readyIds)
            }
            val stage = next
            val sliceEnd = minOf(deadline, clock.instant().plus(sliceLength))
            val job = currentCoroutineContext()[Job]
            val keepGoing: () -> Boolean = {
                job?.isActive != false &&
                    clock.instant().isBefore(sliceEnd) &&
                    requested.get().none { it < stage.id } &&
                    waiters.get() == 0 &&
                    !hold.outranked(lane) &&
                    Gate.waitFor(stage.id, phone(), rules()) == null
            }
            if (last != null && last !== stage) moveOn(last)
            last = stage
            state.update { it.copy(running = stage.id) }
            val slice =
                try {
                    stage.slice(keepGoing).also { failing.remove(stage.id) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    settled[stage.id] = SetAside(clock.instant().plus(RECHECK))
                    threw(stage.id, e, onSlice)
                    continue
                }
            onSlice(stage.id, slice)
            unfinished = stage.id.takeIf { slice == Slice.More }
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
                look.waits.keys.any { Gate.waitFor(it, conditions(), rules()) == null } ||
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
            failed(stage.id, e)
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

        private const val BACKOFF_DOUBLINGS = 10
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
    val intents: List<IntentState> = emptyList(),
    val active: Set<StageId> = setOfNotNull(running),
) {
    /** As counted when its slice began, so it doesn't restart with each slice. */
    val runningLeft: Int? get() = left(running)

    fun left(stage: StageId?): Int? = stages.firstOrNull { it.id == stage }?.left
}
