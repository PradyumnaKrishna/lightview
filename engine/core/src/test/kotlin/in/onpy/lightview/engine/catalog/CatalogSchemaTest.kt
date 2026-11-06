// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.catalog

import app.cash.sqldelight.Query
import app.cash.sqldelight.driver.jdbc.ConnectionManager
import app.cash.sqldelight.driver.jdbc.JdbcDriver
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * Catalogs from before the squash open as the squashed schema with their data: the
 * snapshots are the schemas 14 and 18 that earlier versions left on phones and in backups.
 */
class CatalogSchemaTest {
    private val files = mutableListOf<File>()
    private val drivers = mutableListOf<OneConnectionDriver>()

    @AfterTest
    fun cleanUp() {
        drivers.forEach { it.close() }
        files.forEach { it.delete() }
    }

    @Test
    fun `a 0_4_2 catalog keeps its folders, files and content keys`() {
        val file = legacy(18)
        sql(
            file,
            "INSERT INTO library_source(id, kind, root, display_name, created_at) " +
                "VALUES (1, 'drive', 'root', 'Photos', 0)",
            "INSERT INTO source_object(id, source_id, locator, name, parent_path, kind, size, modified_at, " +
                "mime_type, revision, first_seen_scan, last_seen_scan) " +
                "VALUES (1, 1, 'file-id', 'IMG_1.jpg', '2024', 'image', 10, 20, 'image/jpeg', 3, 1, 1)",
            "INSERT INTO asset(id, source_object_id, kind, local_date_time, created_at) VALUES ('a', 1, 'image', 5, 0)",
            // Processed under the old path it had before Reconnect: the key kept data is filed under.
            "INSERT INTO processing_state(asset_id, content_key, content_size, content_modified_at, " +
                "extractor_version, rules_version, updated_at) VALUES ('a', 'old/path|10|20', 10, 20, 1, 1, 0)",
        )

        val catalog = openCatalog(driver(file))

        assertEquals(
            "old/path|10|20",
            catalog.previewQueries
                .contentOf("a")
                .executeAsOne()
                .content_key,
        )
        assertEquals(
            listOf("Photos"),
            catalog.librarySourceQueries
                .all()
                .executeAsList()
                .map { it.display_name },
        )
    }

    @Test
    fun `a 0_3_5 catalog becomes exactly the schema a new install creates`() {
        val converted = legacy(14)
        openCatalog(driver(converted))
        val fresh = File.createTempFile("fresh", ".db").also { files += it }
        openCatalog(driver(fresh))

        assertEquals(schema(fresh), schema(converted))
    }

    @Test
    fun `a catalog older than 0_3_5's is refused, not guessed at`() {
        val file = legacy(14).also { sql(it, "PRAGMA user_version = 13") }

        assertFailsWith<IllegalStateException> { openCatalog(driver(file)) }
    }

    /** A copy of the snapshot of [version], marked with it as a phone's file would be. */
    private fun legacy(version: Int): File {
        val file = File.createTempFile("catalog-$version", ".db").also { files += it }
        javaClass.getResourceAsStream("/catalog-legacy/$version.db")!!.use { input ->
            file.outputStream().use { input.copyTo(it) }
        }
        sql(file, "PRAGMA user_version = $version")
        return file
    }

    private fun sql(file: File, vararg statements: String) =
        DriverManager.getConnection("jdbc:sqlite:${file.path}").use { c ->
            c.createStatement().use { s -> statements.forEach(s::execute) }
        }

    /** Every table, index and view, by name, with its SQL. */
    private fun schema(file: File): Map<String, String?> =
        DriverManager.getConnection("jdbc:sqlite:${file.path}").use { c ->
            c.createStatement().use { s ->
                s.executeQuery("SELECT name, sql FROM sqlite_master WHERE name NOT LIKE 'sqlite_%'").use { r ->
                    buildMap { while (r.next()) put(r.getString(1), r.getString(2)) }
                }
            }
        }

    private fun driver(file: File) = OneConnectionDriver(file).also { drivers += it }
}

/** A database file over one connection with foreign keys on, as Android's driver keeps it. */
private class OneConnectionDriver(file: File) : JdbcDriver() {
    private val connection =
        DriverManager.getConnection("jdbc:sqlite:${file.path}").apply {
            createStatement().use { it.execute("PRAGMA foreign_keys = ON") }
        }
    override var transaction: ConnectionManager.Transaction? = null

    override fun getConnection(): Connection = connection

    override fun closeConnection(connection: Connection) = Unit

    override fun Connection.beginTransaction() = run(this, "BEGIN")

    override fun Connection.endTransaction() = run(this, "COMMIT")

    override fun Connection.rollbackTransaction() = run(this, "ROLLBACK")

    override fun addListener(vararg queryKeys: String, listener: Query.Listener) = Unit

    override fun removeListener(vararg queryKeys: String, listener: Query.Listener) = Unit

    override fun notifyListeners(vararg queryKeys: String) = Unit

    override fun close() = connection.close()

    private fun run(connection: Connection, sql: String) {
        connection.createStatement().use { it.execute(sql) }
    }
}
