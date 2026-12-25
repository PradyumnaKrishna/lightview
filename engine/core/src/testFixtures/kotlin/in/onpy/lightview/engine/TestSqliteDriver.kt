// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine

import app.cash.sqldelight.Query
import app.cash.sqldelight.driver.jdbc.ConnectionManager
import app.cash.sqldelight.driver.jdbc.JdbcDriver
import java.io.File
import java.lang.ref.Cleaner
import java.sql.Connection
import java.sql.DriverManager
import java.util.Properties
import java.util.concurrent.ConcurrentLinkedDeque

/**
 * A SQLite database in a temporary file that behaves as Android's does: a connection for each
 * thread using it at once, WAL, and transactions that take the write lock when they begin, as
 * `SQLiteDatabase.beginTransaction` does. A pass meters reads on IO threads (budget
 * writes) while its own transactions run, and the two then wait for each other.
 *
 * A connection is kept for the next statement, as Android's pool keeps it: opening one parses the
 * whole schema again, and closing the last one checkpoints the log.
 *
 * SQLDelight's `JdbcSqliteDriver` cannot: in memory it shares one connection across
 * threads, and over a file it begins deferred transactions, which fail at once as "busy"
 * when two threads' transactions both read and then write.
 */
class TestSqliteDriver : JdbcDriver() {
    private val url = "jdbc:sqlite:" + temporaryFile()

    private val properties =
        Properties().apply {
            put("foreign_keys", "true")
            put("busy_timeout", "10000")
            put("journal_mode", "WAL")
            put("transaction_mode", "IMMEDIATE")
        }
    private val idle = Idle().also { CLEANER.register(this, it) }
    private val transactions = ThreadLocal<ConnectionManager.Transaction>()
    private val listeners = mutableMapOf<String, MutableSet<Query.Listener>>()

    override var transaction: ConnectionManager.Transaction?
        get() = transactions.get()
        set(value) {
            val ending = transactions.get()
            transactions.set(value)
            if (value == null && ending != null) closeConnection(ending.connection)
        }

    override fun getConnection(): Connection =
        idle.connections.pollFirst() ?: DriverManager.getConnection(url, properties)

    // A transaction's connection stays open until it ends; see [transaction].
    override fun closeConnection(connection: Connection) {
        if (transaction == null) idle.connections.addFirst(connection)
    }

    override fun addListener(vararg queryKeys: String, listener: Query.Listener) =
        synchronized(listeners) { queryKeys.forEach { listeners.getOrPut(it) { mutableSetOf() } += listener } }

    override fun removeListener(vararg queryKeys: String, listener: Query.Listener) =
        synchronized(listeners) { queryKeys.forEach { listeners[it]?.remove(listener) } }

    override fun notifyListeners(vararg queryKeys: String) =
        synchronized(listeners) { queryKeys.flatMap { listeners[it].orEmpty() }.toSet() }
            .forEach(Query.Listener::queryResultsChanged)

    /** Closed once a test lets its driver go, as no test closes one. */
    private class Idle : Runnable {
        val connections = ConcurrentLinkedDeque<Connection>()

        override fun run() = generateSequence(connections::pollFirst).forEach(Connection::close)
    }

    private companion object {
        val CLEANER: Cleaner = Cleaner.create()

        /** A connection still open as the tests end leaves its log and shared memory files behind. */
        fun temporaryFile(): String {
            val path = File.createTempFile("catalog", ".db").path
            for (suffix in listOf("", "-wal", "-shm")) File(path + suffix).deleteOnExit()
            return path
        }
    }
}
