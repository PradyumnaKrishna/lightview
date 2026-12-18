// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work

import kotlinx.coroutines.flow.StateFlow

/** @property phone kept current by the platform, so the gate before each file reads a field. */
class WorkPorts(
    val phone: StateFlow<PhoneState>,
    val presence: AppPresence,
    val scheduler: Scheduler,
    val notices: WorkNotices,
)

fun interface WorkNotices {
    /** The work notification a process that died left: it is ongoing, so the user can't swipe it. */
    fun clearLeftOverWork()
}
