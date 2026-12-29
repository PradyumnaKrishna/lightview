// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work

import kotlinx.coroutines.flow.StateFlow

/** @property phone kept current by the platform, so the gate before each file reads a field. */
class WorkPorts(
    val phone: StateFlow<PhoneState>,
    val presence: AppPresence,
    val scheduler: Scheduler,
    val storage: StorageNotices,
    val notices: WorkNotices,
)

fun interface StorageNotices {
    /** [low]: too little is free, so background work waits, and only the user can make room. Told at each change. */
    fun show(low: Boolean)
}

fun interface WorkNotices {
    /** The work notification a process that died left: it is ongoing, so the user can't swipe it. */
    fun clearLeftOverWork()
}
