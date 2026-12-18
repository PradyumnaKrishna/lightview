// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.time.Duration

class FakeWorkRequests : WorkRequests {
    val asked = mutableListOf<StageId>()

    override val inFront = false

    override val status: StateFlow<PipelineStatus> =
        MutableStateFlow(PipelineStatus(running = null, stages = emptyList()))

    override fun askWhileOpen(stage: StageId) = ask(stage)

    override fun ask(stage: StageId) {
        asked += stage
    }

    override fun askLater(stage: StageId, after: Duration) = ask(stage)

    override fun appRun(stage: StageId) = false
}
