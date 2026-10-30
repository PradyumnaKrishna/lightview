// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup

import app.cash.sqldelight.Query
import app.cash.sqldelight.driver.jdbc.ConnectionManager
import app.cash.sqldelight.driver.jdbc.JdbcDriver
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.openCatalog
import `in`.onpy.lightview.engine.catalog.openKept
import `in`.onpy.lightview.engine.catalog.openUser
import `in`.onpy.lightview.engine.io.LocalFiles
import `in`.onpy.lightview.engine.kept.db.KeptDatabase
import `in`.onpy.lightview.engine.kept.db.Master
import `in`.onpy.lightview.engine.user.Fingerprint
import `in`.onpy.lightview.engine.user.Mark
import `in`.onpy.lightview.engine.user.UserData
import `in`.onpy.lightview.engine.user.db.UserDatabase
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.time.Instant
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FullBackupTest {
    @TempDir
    lateinit var dir: File

    private val drivers = mutableListOf<FileDriver>()

    @AfterTest
    fun close() = drivers.forEach { it.close() }

    /** The engine's three databases over files in [root], in WAL mode as on the phone. */
    private inner class Phone(val root: File) {
        val files = LocalFiles(root.also { it.mkdirs() })

        private fun driver(name: String) =
            FileDriver(files.database(name)).also {
                drivers += it
                it.execute(null, "PRAGMA journal_mode=WAL", 0)
            }

        val catalog: CatalogDatabase by lazy { openCatalog(driver("catalog.db")) }
        val kept: KeptDatabase by lazy { openKept(driver("kept.db")) }
        val user: UserDatabase by lazy { openUser(driver("user.db")) }
        val userData by lazy { UserData(user, catalog) }

        val restore = RestoreStaging(files) { catalog, kept -> forgetMasterFilesIn(catalog, kept) }

        fun sources() =
            catalog.librarySourceQueries
                .all()
                .executeAsList()
                .map { it.display_name }
    }

    private fun forgetMasterFilesIn(catalogFile: File, keptFile: File) {
        val catalog = FileDriver(catalogFile)
        val kept = FileDriver(keptFile)
        forgetMasterFiles(openCatalog(catalog), openKept(kept))
        catalog.close()
        kept.close()
    }

    /** `VACUUM INTO` over a connection of its own, as on the phone. */
    private fun snapshot(database: File, into: File) {
        DriverManager.getConnection("jdbc:sqlite:${database.path}").use { connection ->
            connection.prepareStatement("VACUUM INTO ?").use {
                it.setString(1, into.path)
                it.execute()
            }
        }
    }

    private fun backup(phone: Phone, includePreviews: Boolean): ByteArray {
        val out = ByteArrayOutputStream()
        FullBackup(phone.files, ::snapshot).write(out, includePreviews, Instant.EPOCH, "test") { _, _ -> }
        return out.toByteArray()
    }

    private fun restore(zip: ByteArray, into: Phone) {
        assertIs<RestoreStaging.Staged.Ready>(into.restore.stage(ByteArrayInputStream(zip)))
        assertTrue(into.restore.applyIfReady())
    }

    private val photo = Fingerprint("a".repeat(64))

    @Test
    fun `a backup made while the engine writes restores the state committed when it began`() {
        val old = Phone(File(dir, "old"))
        old.catalog.librarySourceQueries.insert("local", "/a", "Indexed", 0)
        old.userData.mark(setOf(photo), Mark.Favorite, on = true)

        // A write in flight while the databases are snapshotted: neither blocks the other.
        val zip =
            old.catalog.transactionWithResult {
                old.catalog.librarySourceQueries.insert("local", "/b", "Being added", 0)
                backup(old, includePreviews = false)
            }

        val new = Phone(File(dir, "new"))
        restore(zip, new)
        assertEquals(listOf("Indexed"), new.sources())
        assertEquals(old.userData.snapshot(), new.userData.snapshot())
    }

    @Test
    fun `a staging that was never marked ready is not applied`() {
        val old = Phone(File(dir, "old"))
        old.catalog.librarySourceQueries.insert("local", "/a", "From the backup", 0)
        val zip = backup(old, includePreviews = false)
        val new = Phone(File(dir, "new"))
        assertIs<RestoreStaging.Staged.Ready>(new.restore.stage(ByteArrayInputStream(zip)))
        // As if killed while extracting: everything is there but the marker.
        File(new.files.root, "restore/READY").delete()

        assertFalse(new.restore.applyIfReady())
        assertEquals(emptyList(), new.sources())
    }

    @Test
    fun `a backup without previews restores with them to be downloaded again`() {
        val old = Phone(File(dir, "old"))
        old.catalog.previewQueries.setMaster("key", "kept")
        old.kept.keptQueries.putMaster(Master("key", 1, 10, 10, 3, 3, 0, null))
        old.files.masters.mkdirs()
        File(old.files.masters, "m.webp").writeBytes(byteArrayOf(1, 2, 3))
        old.files.thumbnails.mkdirs()
        File(old.files.thumbnails, "t.webp").writeBytes(byteArrayOf(4))
        val zip = backup(old, includePreviews = false)

        val new = Phone(File(dir, "new"))
        new.files.masters.mkdirs()
        File(new.files.masters, "stale.webp").writeBytes(byteArrayOf(5))
        restore(zip, new)

        assertNull(
            new.catalog.previewQueries
                .stateOf("key")
                .executeAsOne()
                .master,
        )
        assertNull(
            new.kept.keptQueries
                .masterFor("key")
                .executeAsOneOrNull(),
        )
        assertEquals(
            emptyList(),
            new.files.masters
                .list()
                ?.toList()
                .orEmpty(),
        )
        assertTrue(File(new.files.thumbnails, "t.webp").isFile)
    }
}

/**
 * A database file over one connection, as Android's driver keeps it. (The JDBC SQLite
 * driver opens a connection per statement for files, which the raw BEGIN of schema
 * creation does not survive.)
 */
private class FileDriver(file: File) : JdbcDriver() {
    private val connection = DriverManager.getConnection("jdbc:sqlite:${file.path}")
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
        connection.prepareStatement(sql).use { it.execute() }
    }
}
