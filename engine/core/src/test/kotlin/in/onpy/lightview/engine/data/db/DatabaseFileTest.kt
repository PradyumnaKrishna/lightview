// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.data.db

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import java.io.File
import java.nio.file.Files
import java.sql.DriverManager
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DatabaseFileTest {
    private val folder = Files.createTempDirectory("wal").toFile()
    private val file = File(folder, "a.db")
    private val log = File(folder, "a.db-wal")
    private val url = "jdbc:sqlite:${file.path}"

    // Keeps the log from being deleted as the driver's last connection closes, as the app's open database does.
    private val open =
        DriverManager.getConnection(url).apply {
            createStatement().use {
                it.execute("PRAGMA journal_mode = WAL")
                it.execute("CREATE TABLE t (x BLOB)")
                it.execute("INSERT INTO t VALUES (randomblob(1000000))")
            }
        }

    @AfterTest
    fun cleanUp() {
        open.close()
        folder.deleteRecursively()
    }

    @Test
    fun `a checkpoint empties the write-ahead log`() {
        assertTrue(log.length() > 1_000_000)

        assertTrue(DatabaseFile(JdbcSqliteDriver(url)).checkpoint())

        assertEquals(0, log.length())
    }

    @Test
    fun `compacting leaves no log the size of the database`() {
        assertTrue(DatabaseFile(JdbcSqliteDriver(url)).vacuum())

        assertEquals(0, log.length())
    }
}
