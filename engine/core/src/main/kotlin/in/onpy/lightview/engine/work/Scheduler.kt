// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work

import java.time.Duration
import java.time.Instant

/** The platform's background runs, which start the process when it isn't running. */
interface Scheduler :
    LaneRuns,
    ScheduleFollowing

/**
 * What the lanes ask for: one-off runs of every lane, and the analysis job only the system starts. Each call
 * may block: call on IO.
 */
interface LaneRuns {
    fun runNow(delay: Duration = Duration.ZERO)

    /** A run already waiting under the same constraints and due no later stays in place of a new one. */
    fun after(next: Next.FollowUps)

    /**
     * A run the user asked for from the visible app; [estimatedBytes] for the system's planning, null when
     * not known.
     */
    fun ownerJob(unmetered: Boolean, estimatedBytes: Long?)

    /** [finishing] is the job now ending, if any. */
    fun analysisAfter(outcome: RunOutcome, chargingOnly: Boolean, now: Instant, finishing: Int? = null)
}

/** How often a background run starts when nothing asks for one. */
val PERIODIC_EVERY: Duration = Duration.ofHours(6)

/** What the settings set in the schedule. Each call may block: call on IO. */
interface ScheduleFollowing {
    /** Periodic runs under the mobile-data switches. */
    fun followSettings(onMobile: Set<MobileData>)

    fun analysisChargingChanged(chargingOnly: Boolean)

    fun resumeAfter(after: Duration)

    fun cancelResume()
}
