// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.data.choices

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.data.identity.Fingerprint
import `in`.onpy.lightview.engine.library.folders.LibrarySourceRows
import `in`.onpy.lightview.engine.user.db.UserDatabase
import java.time.Clock

fun testChoices(user: UserDatabase, catalog: CatalogDatabase, clock: Clock = Clock.systemUTC()): Choices =
    Choices(user, catalog, clock, LibrarySourceRows(catalog))

data class MarkEntry(val fingerprint: Fingerprint, val mark: Mark, val markedAt: Long)

/** The folded marks, so a test holds what a merge or a restore folded rather than what it logged. */
fun UserDatabase.markSnapshot(): List<MarkEntry> =
    userQueries.marks().executeAsList().map { m ->
        MarkEntry(Fingerprint(m.fingerprint), Mark.entries.first { it.dbValue == m.kind }, m.marked_at)
    }
