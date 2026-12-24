// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work
import `in`.onpy.lightview.engine.common.Basics
import `in`.onpy.lightview.engine.common.Preference
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import java.time.Instant

typealias LaneOutcomes = Map<Lane, RunOutcome>

/**
 * Every lane's [Pipeline], each run on its own: a slice in one never holds another, and the lanes that
 * take turns share one [Turns]. What is asked of them, and their status, is kept in [LaneAsks].
 */
class Lanes internal constructor(
    stages: List<Pipeline.Stage>,
    private val asks: LaneAsks,
    private val prefs: Preference<WorkPreferences>,
    private val requests: PipelineRequests,
    conditions: () -> Conditions,
    basics: Basics,
) {
    private val clock = basics.clock

    private val turns = Turns(clock)

    // Reads the asks' file: call on IO.
    internal fun rules(): Rules = Rules.of(prefs.value, requests.get(), clock.instant())

    val pipelines: Map<Lane, Pipeline> =
        stages.sortedBy { it.id }.groupBy { it.id.lane }.mapValues { (lane, own) ->
            val context =
                object : Pipeline.Context {
                    override fun rules() = this@Lanes.rules()

                    override fun conditions() = conditions.invoke()

                    override fun failed(stage: StageId, e: Exception) = basics.log.error("stage $stage failed", e)

                    override fun looked(states: List<StageState>, stalled: Set<StageId>, at: Instant) =
                        endOneOffs(lane, states, stalled, at)
                }
            Pipeline(own, asks.lane(lane), context, clock, hold = if (lane.takesTurns) turns else OwnLock())
        }

    val busy: Boolean get() = pipelines.values.any { it.busy }

    val status: StateFlow<PipelineStatus> = asks.status

    init {
        // One status for the app, the notification and sync. Its running stage is what a single line
        // shows: analysis only when nothing else runs, as it runs for hours beside the rest.
        asks.follow(
            combine(pipelines.values.map { it.status }) { all ->
                val active = all.mapNotNullTo(sortedSetOf()) { it.running }
                PipelineStatus(
                    running = active.firstOrNull { it != StageId.Analysis } ?: active.firstOrNull(),
                    stages = all.flatMap { it.stages }.sortedBy { it.id },
                    active = active,
                )
            },
        )
    }

    /**
     * Runs [only] those lanes, at once, until each is done, waits, or [deadline] passes. A lane that ended idle, waiting or
     * paused looks again when another does work, waiting for the turn if it must: one lane's work gives another its
     * own (a file read, then its preview), and a job, unlike the open app, gets no later look. A stage set aside after
     * a Done slice comes back when its count rises, and once per run when its lane is woken.
     */
    suspend fun run(
        deadline: Instant,
        turn: Pipeline.Turn = Pipeline.Turn.Skip,
        systemJob: Boolean = false,
        appRun: Boolean = false,
        only: Set<Lane> = Lane.entries.toSet(),
        onSlice: (StageId, Pipeline.Slice) -> Unit = { _, _ -> },
    ): LaneOutcomes =
        coroutineScope {
            val pipelines = pipelines.filterKeys { it in only }
            val progress = MutableStateFlow(Progress(running = pipelines.keys))
            // A lane run again, with more left or woken, waits for its turn rather than end Busy and lose its work:
            // up to AWAIT_LIMIT when the open app holds its lane.
            val again = if (turn == Pipeline.Turn.Skip) Pipeline.Turn.Await else turn

            fun early() = clock.instant().isBefore(deadline)

            suspend fun runLane(lane: Lane, pipeline: Pipeline): RunOutcome {
                val setAside = mutableMapOf<StageId, Pipeline.SetAside>()
                val broughtBack = mutableSetOf<StageId>()

                // A done stage's count, taken as another lane commits work, hides that work: a wake brings back
                // each stage set aside done, once a run, so a stuck one can't keep the run going.
                fun wokenTurn(): Pipeline.Turn {
                    setAside.entries.removeAll { (stage, aside) -> aside.left != null && broughtBack.add(stage) }
                    return if (early()) again else Pipeline.Turn.Skip
                }

                var outcome: RunOutcome? = null
                var next = turn
                while (true) {
                    progress.update { it.copy(given = it.given - lane) }
                    val ran =
                        pipeline.run(deadline, next, systemJob, appRun, setAside) { stage, slice ->
                            // A stage that waited or failed did no work, so it gives no other lane any.
                            if (slice == Pipeline.Slice.Done || slice == Pipeline.Slice.More) {
                                progress.update { it.worked(by = lane) }
                            }
                            onSlice(stage, slice)
                        }
                    // A re-run that couldn't hold the lane leaves the earlier outcome, whose follow-up stands.
                    outcome = outcome.takeIf { ran == RunOutcome.Busy } ?: ran
                    val idle = ran is RunOutcome.Idle || ran is RunOutcome.WaitFor || ran is RunOutcome.Paused
                    next =
                        when {
                            ran is RunOutcome.More && early() -> again
                            idle && woken(lane, progress) -> wokenTurn()
                            else -> return outcome.also { progress.update { it.ended(lane) } }
                        }
                }
            }

            pipelines
                .map { (lane, pipeline) -> async { lane to runLane(lane, pipeline) } }
                .awaitAll()
                .toMap()
        }

    /** False once no lane runs, so nothing can give this one work any more. */
    private suspend fun woken(lane: Lane, progress: MutableStateFlow<Progress>): Boolean {
        val after = progress.updateAndGet { if (lane in it.given) it else it.ended(lane).waitingAlso(lane) }
        return lane in after.given || lane in progress.first { lane !in it.waiting }.running
    }

    /**
     * A lane waits only while another runs. [given]: lanes another lane's slice gave work to since their run began.
     */
    private data class Progress(
        val running: Set<Lane>,
        val waiting: Set<Lane> = emptySet(),
        val given: Set<Lane> = emptySet(),
    ) {
        fun worked(by: Lane) =
            copy(running = running + waiting, waiting = emptySet(), given = given + running + waiting - by)

        // The last lane to stop releases the waiting ones: nothing can give them work any more.
        fun ended(lane: Lane) = (running - lane).let { if (it.isEmpty()) Progress(it) else copy(running = it) }

        fun waitingAlso(lane: Lane) = if (running.isEmpty()) this else copy(waiting = waiting + lane)
    }

    suspend fun left(): LaneOutcomes = pipelines.mapValues { (_, pipeline) -> pipeline.left() }

    // "Download previews now" ends at a Media look with no preview work, whatever that work waits for. A one-off
    // ended wakes the app's loop, so the status shows what waits now.
    private fun endOneOffs(lane: Lane, states: List<StageState>, stalled: Set<StageId>, at: Instant) {
        fun ended(asks: Asks) =
            asks.copy(
                mobileOnce = asks.mobileOnce?.after(states, at, lane),
                pauseOnce = asks.pauseOnce?.after(states, stalled, at, lane),
                previewsNow = asks.previewsNow && (lane != Lane.Media || states.any { it.id in PREVIEW_STAGES }),
            )
        val before = requests.get()
        if (ended(before) == before) return
        requests.update(::ended)
        asks.wakeUp()
    }

    private companion object {
        val PREVIEW_STAGES = setOf(StageId.FetchPreviews, StageId.Previews)
    }
}
