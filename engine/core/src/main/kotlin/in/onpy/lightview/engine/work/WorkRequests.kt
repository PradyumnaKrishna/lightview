// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Duration

/** How the rest of the engine asks for background work; the lanes run what it records. */
interface WorkRequests {
    val inFront: Boolean

    val status: StateFlow<PipelineStatus>

    /**
     * Records [stage] and wakes the loops, so a running slice of a later stage of its lane yields within one
     * file. Starts no background run.
     */
    fun askWhileOpen(stage: StageId)

    /**
     * [askWhileOpen], and a background run while the app is away. A [StageId.systemJob] stage gets its
     * own job instead, app open or not, and nothing else: a request would only stop its lane's file for
     * a look that can't run it.
     */
    fun ask(stage: StageId)

    /**
     * [ask] after [after], for a lane's stage; at once for zero. With the app away, a background run is queued for
     * then at once, in case the process is frozen. Nothing is asked once [wanted] is false by then.
     */
    fun askLater(stage: StageId, after: Duration, wanted: () -> Boolean = { true })

    /** Whether the open app's own run holds [stage]'s lane now. */
    fun appRun(stage: StageId): Boolean

    /** Asks the phone's own index to look now: it runs apart from the lanes, whatever the pause. */
    fun askPhone()
}

/** Built before the stages, which take it as their [WorkRequests]; the lanes and their loops read it. */
internal class LaneAsks(
    private val runs: LaneRuns,
    private val presence: AppPresence,
    private val scope: CoroutineScope,
) : WorkRequests {
    private val lanes = Lane.entries.associateWith(::LaneState)

    // A count, not a channel: every lane's loop sees each wake.
    private val wakeCount = MutableStateFlow(0L)

    val wakes: StateFlow<Long> = wakeCount.asStateFlow()

    // One consumer, which may start collecting after the first ask: a conflated channel keeps it until then.
    private val analysis = Channel<Unit>(Channel.CONFLATED)

    val analysisAsked: ReceiveChannel<Unit> = analysis

    private val phone = Channel<Unit>(Channel.CONFLATED)

    val phoneAsked: Flow<Unit> = phone.receiveAsFlow()

    private val shown = MutableStateFlow(PipelineStatus(running = null, stages = emptyList()))

    override val status: StateFlow<PipelineStatus> = shown.asStateFlow()

    override val inFront: Boolean get() = presence.inFront()

    fun lane(lane: Lane): LaneState = lanes.getValue(lane)

    fun follow(status: Flow<PipelineStatus>) {
        scope.launch { status.collect { shown.value = it } }
    }

    /** Records [stage] without waking the loops. */
    fun record(stage: StageId) = lane(stage.lane).request(stage)

    override fun askWhileOpen(stage: StageId) {
        record(stage)
        wakeUp()
    }

    fun wakeUp() = wakeCount.update { it + 1 }

    // The run is queued in line, unlike an ask's, so a failure is the settings' effects' to log.
    fun wakeAll() {
        wakeUp()
        if (!inFront) runs.runNow()
    }

    override fun ask(stage: StageId) {
        if (stage.systemJob) {
            analysis.trySend(Unit)
            return
        }
        askWhileOpen(stage)
        if (!inFront) scope.launch { runs.runNow() }
    }

    override fun askLater(stage: StageId, after: Duration, wanted: () -> Boolean) {
        require(!after.isNegative) { "asked $after from now" }
        if (after.isZero) return ask(stage)
        scope.launch {
            if (!inFront) runs.runNow(delay = after)
            delay(after.toMillis())
            if (wanted()) ask(stage)
        }
    }

    override fun appRun(stage: StageId): Boolean = lane(stage.lane).appRun

    override fun askPhone() {
        phone.trySend(Unit)
    }
}

/** The stages that redo a file's work once its attempts or kept data are reset. */
internal fun WorkRequests.askFileWorkAgain() =
    listOf(StageId.Details, StageId.Derive, StageId.Previews, StageId.Analysis).forEach(::ask)

/** Whether the app is in sight, as the platform reports it the moment it comes and goes. */
fun interface AppPresence {
    fun inFront(): Boolean
}
