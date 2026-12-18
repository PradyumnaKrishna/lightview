// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work
import `in`.onpy.lightview.engine.backup.sync.state.IntentState
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import java.time.Clock
import java.time.Instant

typealias LaneOutcomes = Map<Lane, RunOutcome>

/**
 * Every lane's [Pipeline], each run on its own: a slice in one never holds another, and the lanes that
 * take turns share one [Turns]. What is asked of them, and their status, is kept in [LaneAsks].
 */
class Lanes internal constructor(
    stages: List<Pipeline.Stage>,
    asks: LaneAsks,
    rules: () -> Rules,
    conditions: () -> Conditions,
    clock: Clock,
    failed: (StageId, Exception) -> Unit = { _, _ -> },
    intents: () -> List<IntentState> = { emptyList() },
    looked: (Lane, List<StageState>, Instant) -> Unit = { _, _, _ -> },
) {
    private val turns = Turns(clock)

    val pipelines: Map<Lane, Pipeline> =
        stages.sortedBy { it.id }.groupBy { it.id.lane }.mapValues { (lane, own) ->
            Pipeline(
                own,
                asks.lane(lane),
                rules,
                conditions,
                clock,
                failed = failed,
                looked = { states, at -> looked(lane, states, at) },
                hold = if (lane.takesTurns) turns else OwnLock(),
            )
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
                    intents = intents(),
                    active = active,
                )
            },
        )
    }

    /** Runs every lane at once until each is done, waits, or [deadline] passes. */
    suspend fun run(
        deadline: Instant,
        turn: Pipeline.Turn = Pipeline.Turn.Skip,
        systemJob: Boolean = false,
        appRun: Boolean = false,
        onSlice: (StageId, Pipeline.Slice) -> Unit = { _, _ -> },
    ): LaneOutcomes =
        coroutineScope {
            pipelines
                .map { (lane, pipeline) -> async { lane to pipeline.run(deadline, turn, systemJob, appRun, onSlice) } }
                .awaitAll()
                .toMap()
        }

    suspend fun left(): LaneOutcomes = pipelines.mapValues { (_, pipeline) -> pipeline.left() }
}
