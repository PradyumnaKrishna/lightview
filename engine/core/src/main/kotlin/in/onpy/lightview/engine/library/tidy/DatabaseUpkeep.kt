// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.tidy

import `in`.onpy.lightview.engine.data.db.DatabaseFile
import `in`.onpy.lightview.engine.data.db.Databases
import `in`.onpy.lightview.engine.data.db.IN_CHUNK
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

/**
 * Keeps the databases small and their queries planned well. Drops only the catalog's own log of walks and
 * daily downloads, never a row of `user.db` or `kept.db`. Blocks: call on IO.
 */
internal class DatabaseUpkeep(
    private val databases: Databases,
    private val clock: Clock,
    private val anyPoorVectors: () -> Boolean,
    private val dropPoorVectors: () -> Unit,
) {
    private val scanRuns = databases.catalog.scanRunQueries
    private val usage = databases.catalog.downloadUsageQueries

    /** Waits [HISTORY_SLACK] past [HISTORY_KEPT], so a row expiring each day doesn't ask for a run each day. */
    fun anyDue(): Boolean = wantsCompacting() || anyHistoryBefore(expiry().minus(HISTORY_SLACK)) || anyPoorVectors()

    /**
     * Any space worth a rewrite counts, where `kept.db` waits until most of it is free: removing one feature may
     * leave the other's results as the larger part, and this file is far smaller.
     */
    fun wantsCompacting(): Boolean = databases.derivedFile.freeBytes() >= DatabaseFile.COMPACT_FROM_BYTES

    /**
     * Takes the vectors no face needs any more first, so the space they leave counts. On a full phone `derived.db`
     * stays as it is until the next daily look.
     *
     * @return false when [keepGoing] stopped it first.
     */
    fun compact(keepGoing: () -> Boolean): Boolean {
        if (!anyPoorVectors() && !wantsCompacting()) return true
        if (!keepGoing()) return false
        dropPoorVectors()
        if (!wantsCompacting()) return true
        databases.derivedFile.vacuum()
        return true
    }

    fun pruneHistory() {
        val before = expiry()
        databases.catalog.transaction {
            scanRuns
                .spent(before.toEpochMilli())
                .executeAsList()
                .chunked(IN_CHUNK)
                .forEach { scanRuns.deleteAll(it) }
            usage.prune(dayOf(before))
        }
    }

    /** Then empties the write-ahead logs, which hold what the whole of Tidy wrote. */
    fun optimize() =
        databases.files.forEach {
            it.optimize()
            it.checkpoint()
        }

    private fun expiry(): Instant = clock.instant().minus(HISTORY_KEPT)

    private fun anyHistoryBefore(before: Instant): Boolean =
        usage.anyBefore(dayOf(before)).executeAsOne() ||
            scanRuns.spent(before.toEpochMilli()).executeAsList().isNotEmpty()

    private fun dayOf(at: Instant): String = at.atZone(ZoneOffset.UTC).toLocalDate().toString()

    companion object {
        val HISTORY_KEPT: Duration = Duration.ofDays(90)
        val HISTORY_SLACK: Duration = Duration.ofDays(30)
    }
}
