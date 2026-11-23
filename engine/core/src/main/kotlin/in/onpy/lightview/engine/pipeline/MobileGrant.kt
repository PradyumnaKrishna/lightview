// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.pipeline

import java.time.Instant

/**
 * The user's yes to mobile data for work they started at [at]. It ends at the first of: no stage
 * with work needing its kinds; every such stage waiting for the daily limit or the charger, which
 * the yes doesn't lift; [until], the end of that local day. A walk keeps Details live, as the files
 * it lists are read next.
 */
data class MobileGrant(val kinds: Set<DataKind>, val at: Instant, val until: Instant) {
    fun liveAt(now: Instant): Set<DataKind> = if (now.isBefore(until)) kinds else emptySet()

    /** Null once nothing is left. A look taken before [at] may not have seen the work asked for. */
    fun after(stages: List<StageState>, lookedAt: Instant): MobileGrant? {
        if (!lookedAt.isBefore(until)) return null
        if (lookedAt.isBefore(at)) return this
        val working =
            stages
                .filter { it.waiting !is Wait.DailyLimit && it.waiting != Wait.Charger }
                .flatMapTo(mutableSetOf()) { it.id.needs.mobile }
        if (DataKind.Check in working) working += DataKind.Details
        val left = kinds intersect working
        return if (left.isEmpty()) null else copy(kinds = left)
    }

    companion object {
        /** One grant, so the latest tap's bounds hold for all its kinds. */
        fun given(grant: MobileGrant?, kinds: Set<DataKind>, at: Instant, until: Instant): MobileGrant =
            MobileGrant(kinds + grant?.liveAt(at).orEmpty(), at, until)
    }
}
