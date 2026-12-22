// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.data.choices

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.data.choices.ChoiceLog.Companion.RETIRED
import `in`.onpy.lightview.engine.data.db.IN_CHUNK
import `in`.onpy.lightview.engine.user.db.Problem_ignored
import `in`.onpy.lightview.engine.user.db.UserDatabase
import java.time.Clock

class Choices internal constructor(
    user: UserDatabase,
    catalog: CatalogDatabase,
    clock: Clock,
    folderRows: FolderRows,
) {
    private val folderKind = FolderChoices.Kind(user, folderRows)
    private val markKind = MarkKind(user, catalog)
    private val personKind = PersonChoices.Kind(user)
    private val kinds = listOf(folderKind, markKind, personKind, ProblemKind(user, catalog))

    val log = ChoiceLog(user, catalog, clock, kinds)
    val folders = FolderChoices(log, folderKind, user)
    val marks = Marks(log, markKind, user, catalog, folders)
    val people = PersonChoices(log, personKind, user)
    val problems = IgnoredProblems(log, user, catalog)

    /** Run once when the engine opens, before anything reads either database. True when it refilled the mirror. */
    fun syncMirror(): Boolean = log.syncMirror()

    /**
     * Operations on unknown fields are kept unfolded, so a newer version's choices survive a round trip;
     * ones on [RETIRED] fields are dropped. One dated ahead is held back ([ChoiceLog.hold]).
     *
     * Counts gains on the choices, not the log, which may grow while nothing changes. Only the keys [ops] touch are
     * copied: a joining device merges many batches, each would refill everything.
     *
     * @param synced came through Drive sync, so this device never publishes them again.
     */
    fun mergeLog(ops: List<LoggedOp>, synced: Boolean = false): MergeReport {
        log.releaseHeld()
        val (valid, malformed) =
            ops.filter { it.field !in RETIRED }.partition { kinds.kindOf(it.field)?.isWellFormed(it) ?: true }
        val due = log.hold(valid, synced)
        val keys = due.map { it.subject to it.field }
        val fingerprints = due.filter { it.field in MARK_FIELDS }.map { it.subject }.distinct()
        return log.locked {
            val before = marks.marksOn(keys)
            log.write(due.map { it.toOp() }, copy = { kinds.copy(keys) }, synced = synced)
            val after = marks.marksOn(keys)
            val matched = marks.matched(fingerprints)
            MergeReport((after - before).size, matched, fingerprints.size - matched, malformed.size)
        }
    }

    fun releaseHeld(): Int = log.releaseHeld()
}

data class MergeReport(
    val marksAdded: Int,
    val matched: Int,
    /** No indexed file has these yet; they attach as indexing finds them. */
    val waiting: Int,
    val skipped: Int = 0,
)

/** Ignored problems are this device's own: never synced, though a backup carries them. */
class IgnoredProblems internal constructor(private val log: ChoiceLog, user: UserDatabase, catalog: CatalogDatabase) {
    private val choices = user.userQueries
    private val mirror = catalog.userMirrorQueries

    fun ignored(): List<Problem_ignored> = choices.ignoredProblems().executeAsList()

    fun ignore(problems: Collection<Problem_ignored>) {
        if (problems.isEmpty()) return
        log.write(
            emptyList(),
            copy = { problems.forEach { mirror.putIgnored(it.stage, it.content_key) } },
            local = { problems.forEach { choices.ignoreProblem(it.stage, it.content_key) } },
        )
    }

    /** Every stage's problem of [contentKeys] counts again. */
    fun unignore(contentKeys: Collection<String>) {
        if (contentKeys.isEmpty()) return
        log.write(
            emptyList(),
            copy = { contentKeys.chunked(IN_CHUNK).forEach(mirror::removeIgnored) },
            local = { contentKeys.chunked(IN_CHUNK).forEach(choices::unignore) },
        )
    }
}

/** No operations: only the mirror's copy, refilled with the rest. */
internal class ProblemKind(user: UserDatabase, catalog: CatalogDatabase) : ChoiceKind {
    private val choices = user.userQueries
    private val mirror = catalog.userMirrorQueries

    override val fields = emptySet<String>()

    override fun isWellFormed(op: LoggedOp) = false

    override fun copyAll() {
        mirror.clearIgnored()
        choices.ignoredProblems().executeAsList().forEach { mirror.putIgnored(it.stage, it.content_key) }
    }
}

/**
 * Reads the problems ignored in [oldCatalog], a catalog about to be replaced. Older builds kept
 * them only there; a catalog without the table had none.
 */
fun readIgnoredProblems(oldCatalog: SqlDriver): List<Pair<String, String>> {
    val table = "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'problem_ignored'"
    if (!oldCatalog.executeQuery(null, table, { QueryResult.Value(it.next().value) }, 0).value) return emptyList()
    val rows = mutableListOf<Pair<String, String>>()
    oldCatalog.executeQuery(null, "SELECT stage, content_key FROM problem_ignored", { cursor ->
        while (cursor.next().value) rows += cursor.getString(0)!! to cursor.getString(1)!!
        QueryResult.Unit
    }, 0)
    return rows
}

/** Copies the problems ignored in [oldCatalog] into [user]. */
fun keepIgnoredProblems(user: UserDatabase, oldCatalog: SqlDriver) {
    val rows = readIgnoredProblems(oldCatalog)
    if (rows.isEmpty()) return
    user.transaction { rows.forEach { (stage, key) -> user.userQueries.ignoreProblem(stage, key) } }
}
