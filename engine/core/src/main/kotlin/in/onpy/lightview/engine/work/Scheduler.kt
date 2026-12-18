// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work

import kotlinx.coroutines.flow.Flow
import java.time.Duration
import java.time.Instant

/** The platform's background runs, which start the process when it isn't running. */
interface Scheduler :
    LaneRuns,
    ScheduleFollowing {
    fun nextPeriodicRun(): Flow<Instant?>
}

/**
 * What the lanes ask for: one-off runs of every lane, and the analysis job only the system starts. Each call
 * may block: call on IO.
 */
interface LaneRuns {
    fun runNow(delay: Duration = Duration.ZERO)

    /** A busy run's safety net passes [replaceWaiting] false, so it can't push back a run already queued. */
    fun after(next: Next, replaceWaiting: Boolean = true)

    /** A run the user asked for from the visible app; [estimatedBytes] for the system's planning. */
    fun ownerJob(unmetered: Boolean, estimatedBytes: Long)

    /** [finishing] is the job now ending, if any. */
    fun analysisAfter(outcome: RunOutcome, chargingOnly: Boolean, now: Instant, finishing: Int? = null)
}

/** What the settings set in the schedule. Each call may block: call on IO. */
interface ScheduleFollowing {
    /** Periodic runs under the mobile-data switches. */
    fun followSettings(onMobile: Set<MobileData>)

    fun analysisChargingChanged(chargingOnly: Boolean)

    fun resumeAfter(after: Duration)

    fun cancelResume()
}
