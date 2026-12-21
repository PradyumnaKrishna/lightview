// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work
import java.time.Duration
import java.time.Instant

/**
 * Stages the user's own action asked for, which run through the pause this once. A lane's stages leave together, at a
 * look of that lane, taken after [at], that finds each of them with no work, waiting for the daily limit, or set aside
 * after a slice that can't go on by itself: it waited, failed for good, or ended done with its count unchanged. Never
 * while an earlier lane still has stages here: work flows from stage to stage, within a lane (a folder listed, then
 * its files read) and on to later lanes (a file read, then its preview). Each leaving moves [at] to that look, so a
 * later lane needs a look taken after it. All of it ends at [until].
 *
 * A later lane's stages may outlive a background job: in a job a lane looks again only when another lane worked. They
 * end at the lane's next look, or at [until].
 */
internal data class PauseGrant(val stages: Set<StageId>, val at: Instant, val until: Instant) {
    fun liveAt(now: Instant): Set<StageId> = if (now.isBefore(until)) stages else emptySet()

    /**
     * Null once nothing is left. [states] are the stages with work at [lane]'s look; [stalled] those its run set
     * aside after a slice that can't go on by itself: it waited, failed for good, or ended done with its count
     * unchanged.
     */
    fun after(states: List<StageState>, stalled: Set<StageId>, lookedAt: Instant, lane: Lane): PauseGrant? {
        if (!lookedAt.isBefore(until)) return null
        val own = stages.filterTo(HashSet()) { it.lane == lane }
        if (lookedAt.isBefore(at) || own.isEmpty() || stages.any { it.lane < lane }) return this
        if (states.any { it.id in own && it.waiting !is Wait.DailyLimit && it.id !in stalled }) return this
        return (stages - own).takeIf { it.isNotEmpty() }?.let { PauseGrant(it, lookedAt, until) }
    }

    companion object {
        /**
         * A tap left waiting this long is no longer what the user waits for. Longer than the mobile yes, which ends
         * when the daily limit resets: this one spends nothing past the limit, as a stage waiting for it leaves.
         */
        val LASTS: Duration = Duration.ofDays(1)

        /** One grant: the latest tap's bounds hold for every stage still live. */
        fun given(grant: PauseGrant?, stages: Set<StageId>, at: Instant): PauseGrant =
            PauseGrant(stages + grant?.liveAt(at).orEmpty(), at, at.plus(LASTS))
    }
}
