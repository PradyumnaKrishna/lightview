// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work

import java.time.Instant

/** The user's switches the gate reads, and the downloads pause. */
data class WorkPreferences(
    val onMobile: Set<MobileData> = MobileData.ON_BY_DEFAULT,
    val mastersWhileChargingOnly: Boolean = false,
    val backupsWhileChargingOnly: Boolean = false,
    val analysisWhileChargingOnly: Boolean = true,
    val downloadsPaused: Boolean = false,
    /** Null while not paused, or paused until the user resumes. */
    val pausedUntil: Instant? = null,
) {
    init {
        require(pausedUntil == null || downloadsPaused) { "Only a pause can end" }
    }

    /** Ends a pause, timed or not. */
    fun resumed() = copy(downloadsPaused = false, pausedUntil = null)

    /** Null [until] pauses until the user resumes. */
    fun paused(until: Instant?) = copy(downloadsPaused = true, pausedUntil = until)
}
