// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.time.Duration

class FakeWorkRequests(override val inFront: Boolean = false) : WorkRequests {
    val asked = mutableListOf<StageId>()

    var phoneAsks = 0

    override val status: StateFlow<PipelineStatus> =
        MutableStateFlow(PipelineStatus(running = null, stages = emptyList()))

    override fun askWhileOpen(stage: StageId) = ask(stage)

    override fun ask(stage: StageId) {
        asked += stage
    }

    override fun askLater(stage: StageId, after: Duration, wanted: () -> Boolean) = ask(stage)

    override fun appRun(stage: StageId) = false

    override fun askPhone() {
        phoneAsks++
    }
}
