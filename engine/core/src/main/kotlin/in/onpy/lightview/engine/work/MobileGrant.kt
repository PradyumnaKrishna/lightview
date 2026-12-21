// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work
import java.time.Instant

/**
 * The user's yes to mobile data for work they started at [at]. It ends at the first of: no stage
 * with work needing its kinds; every such stage waiting for the daily limit, the charger or the
 * pause, which the yes doesn't lift; [until], the end of that local day.
 */
internal data class MobileGrant(val kinds: Set<MobileData>, val at: Instant, val until: Instant) {
    fun liveAt(now: Instant): Set<MobileData> = if (now.isBefore(until)) kinds else emptySet()

    /**
     * Null once nothing is left. A look taken before [at] may not have seen the work asked for. A
     * look of one [lane] judges only the kinds its stages move; the rest wait for their own lane's.
     */
    fun after(stages: List<StageState>, lookedAt: Instant, lane: Lane? = null): MobileGrant? {
        if (!lookedAt.isBefore(until)) return null
        if (lookedAt.isBefore(at)) return this
        val working =
            stages
                .filter { it.waiting !is Wait.DailyLimit && it.waiting != Wait.Charger && it.waiting !is Wait.Paused }
                .mapNotNullTo(mutableSetOf()) { it.id.mobile }
        val judged = StageId.entries.filter { lane == null || it.lane == lane }.mapNotNullTo(HashSet()) { it.mobile }
        val left = kinds.filterTo(HashSet()) { it !in judged || it in working }
        return if (left.isEmpty()) null else copy(kinds = left)
    }

    companion object {
        /** One grant, so the latest tap's bounds hold for all its kinds. */
        fun given(grant: MobileGrant?, kinds: Set<MobileData>, at: Instant, until: Instant): MobileGrant =
            MobileGrant(kinds + grant?.liveAt(at).orEmpty(), at, until)
    }
}
