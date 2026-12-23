// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.data.db

import app.cash.sqldelight.TransacterImpl
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver

/**
 * The upkeep of one database's file. A phone out of space is an expected outcome: [vacuum], [optimize]
 * and [checkpoint] then return false and leave the database as it was.
 */
internal class DatabaseFile(private val driver: SqlDriver) {
    private val transacter = object : TransacterImpl(driver) {}

    /** Space removed data left, which only [vacuum] gives back to the phone. */
    fun freeBytes(): Long = pragma("freelist_count") * pragma("page_size")

    /** Whether most of the file is free, and enough of it to be worth a rewrite. */
    fun mostlyFree(): Boolean = pragma("freelist_count") * 2 > pragma("page_count") && freeBytes() >= COMPACT_FROM_BYTES

    /** Rewrites the file without its free space. Call outside a transaction: SQLite refuses it in one. */
    fun vacuum(): Boolean = unlessFull { driver.execute(null, "VACUUM", 0) }.also { checkpoint() }

    /**
     * Moves the write-ahead log into the file and empties it: SQLite reuses the log but never shrinks it by itself, so
     * after a bulk write it keeps its largest size. Leaves it for another day while a reader still needs it. Call
     * outside a transaction: SQLite refuses it in one.
     */
    fun checkpoint(): Boolean = unlessFull { pragma("wal_checkpoint(TRUNCATE)") }

    /**
     * Refreshes the query planner's statistics where SQLite finds them missing or out of date. In a transaction,
     * as Android may otherwise run a pragma on one of its read connections.
     */
    fun optimize(): Boolean =
        unlessFull {
            transacter.writing {
                // Bounds the rows read per index: without it, a large library's indexes would be read whole.
                pragma("analysis_limit = $ANALYSIS_LIMIT")
                pragma("optimize = $EVERY_TABLE")
            }
        }

    // A query, as Android runs a statement that returns a row only as one.
    fun pragma(statement: String): Long =
        driver
            .executeQuery(
                null,
                "PRAGMA $statement",
                { QueryResult.Value(if (it.next().value) it.getLong(0) else null) },
                0,
            ).value ?: 0

    private fun unlessFull(write: () -> Unit): Boolean =
        try {
            write()
            true
        } catch (e: Exception) {
            if (LocalStorage.fullIn(e) == null) throw e
            false
        }

    companion object {
        const val COMPACT_FROM_BYTES = 8L shl 20

        /** Within the 100 to 1,000 SQLite recommends. */
        private const val ANALYSIS_LIMIT = 400

        /**
         * Run ANALYZE (0x2), also on tables this connection has not queried (0x10000, ignored before SQLite 3.46):
         * most reads run on other connections.
         */
        private const val EVERY_TABLE = "0x10002"
    }
}
