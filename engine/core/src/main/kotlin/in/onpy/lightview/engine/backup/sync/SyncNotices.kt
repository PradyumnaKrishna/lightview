// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup.sync

import `in`.onpy.lightview.engine.backup.sync.format.DeviceInfo
import `in`.onpy.lightview.engine.backup.sync.state.Milestone

/** Each is called at most once per change; the Android engine posts it as a notification. */
interface SyncNotices {
    /** Null removes the one shown. A problem that passes on its own is never shown. */
    fun problem(problem: SyncProblem?)

    fun reached(milestone: Milestone)

    fun deletedFromDrive()
}

/** How sync names this phone to the user's others. */
fun interface DeviceInfoSource {
    fun info(): DeviceInfo
}
