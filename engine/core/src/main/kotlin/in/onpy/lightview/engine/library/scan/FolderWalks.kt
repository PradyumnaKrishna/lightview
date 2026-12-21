// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.scan

import `in`.onpy.lightview.engine.catalog.db.RunLogQueries
import java.time.Duration
import java.time.Instant

/**
 * A Drive folder's walks: [finished] when its last complete walk ended, if ever; [walkingSince] when a walk under way
 * started, null when none is.
 */
data class FolderWalks(val folder: String, val finished: Instant?, val walkingSince: Instant?) {
    /**
     * Not walked in full for [after]. A walk under way for less than [Scanner.OVERDUE_AFTER] has its chance first, as
     * the first after a long pause does; one that fails ends incomplete, and one stuck running is judged in time.
     */
    fun late(now: Instant, after: Duration): Boolean =
        (finished ?: Instant.EPOCH) < now.minus(after) &&
            (walkingSince == null || walkingSince <= now.minus(Scanner.OVERDUE_AFTER))
}

internal fun RunLogQueries.folderWalks(): List<FolderWalks> =
    lastCompleteWalks().executeAsList().map {
        FolderWalks(
            it.display_name,
            it.finished_at?.let(Instant::ofEpochMilli),
            it.walking_since?.let(Instant::ofEpochMilli),
        )
    }
