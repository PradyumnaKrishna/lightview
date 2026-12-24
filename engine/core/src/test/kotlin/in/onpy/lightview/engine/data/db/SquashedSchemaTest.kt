// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.data.db
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import `in`.onpy.lightview.engine.data.choices.readIgnoredProblems
import `in`.onpy.lightview.engine.data.choices.testChoices
import `in`.onpy.lightview.engine.data.identity.Fingerprint
import java.io.File
import java.nio.file.Files
import java.sql.DriverManager
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class SquashedSchemaTest {
    private val folder = Files.createTempDirectory("databases").toFile()

    @AfterTest
    fun cleanUp() {
        folder.deleteRecursively()
    }

    private fun url(name: String) = "jdbc:sqlite:${File(folder, name).path}"

    private fun jdbc(name: String) = JdbcSqliteDriver(url(name))

    private fun storedVersion(file: File): Long? =
        DriverManager.getConnection("jdbc:sqlite:${file.path}").use { c ->
            c.createStatement().use { s -> s.executeQuery("PRAGMA user_version").use { it.getLong(1) } }
        }

    private fun write(name: String, version: Long) {
        DriverManager.getConnection(url(name)).use { c ->
            c.createStatement().use {
                it.execute("CREATE TABLE leftover(x)")
                it.execute("PRAGMA user_version = $version")
            }
        }
    }

    private fun discard(schema: SquashedSchema, name: String) =
        schema.discardIfOlder(File(folder, name), ::storedVersion)

    @Test
    fun `an older catalog, user or derived file is replaced at open while kept data stays`() {
        val fingerprint = Fingerprint.of(3, byteArrayOf(1, 2, 3))
        jdbc("kept.db").let { driver ->
            openKept(driver).putRead("k1", fingerprint, 3, 1, ByteArray(0), null)
            driver.close()
        }
        // The newest catalog a build before the squash wrote.
        write("catalog.db", 2014)
        listOf("user.db", "derived.db").forEach { write(it, SquashedSchema.SQUASHED) }

        discard(CatalogSchema, "catalog.db")
        discard(UserSchema, "user.db")
        discard(DerivedSchema, "derived.db")
        openCatalog(jdbc("catalog.db"))
        openUser(jdbc("user.db"))
        openDerived(jdbc("derived.db"))

        mapOf(
            "catalog.db" to CatalogSchema,
            "user.db" to UserSchema,
            "derived.db" to DerivedSchema,
        ).forEach { (name, schema) ->
            assertEquals(schema.version, storedVersion(File(folder, name)), name)
        }
        assertEquals("k1", openKept(jdbc("kept.db")).idFor(fingerprint))
    }

    @Test
    fun `problems ignored in a replaced catalog stay ignored in the new one`() {
        DriverManager.getConnection(url("catalog.db")).use { c ->
            c.createStatement().use {
                it.execute("CREATE TABLE problem_ignored(stage TEXT NOT NULL, content_key TEXT NOT NULL)")
                it.execute("INSERT INTO problem_ignored VALUES ('master', 'k1')")
                it.execute("PRAGMA user_version = 2007")
            }
        }
        val user = openUser(jdbc("user.db"))

        CatalogSchema.discardIfOlder(File(folder, "catalog.db"), ::storedVersion) { old, _ ->
            JdbcSqliteDriver("jdbc:sqlite:${old.path}").use {
                readIgnoredProblems(it).forEach { (stage, key) -> user.userQueries.ignoreProblem(stage, key) }
            }
        }
        val catalog = openCatalog(jdbc("catalog.db"))
        testChoices(user, catalog).syncMirror()

        assertEquals(listOf("k1"), catalog.workQueries.ignoredMasters(listOf("k1")).executeAsList())
    }

    @Test
    fun `a fresh catalog is past the squash point, so it is kept at the next open`() {
        jdbc("catalog.db").let { driver ->
            openCatalog(driver)
            driver.close()
        }

        discard(CatalogSchema, "catalog.db")

        assertEquals(CatalogSchema.version, storedVersion(File(folder, "catalog.db")))
    }

    @Test
    fun `a file of the current version is kept, and an empty one is left alone`() {
        write("user.db", UserSchema.version)
        File(folder, "derived.db").createNewFile()

        discard(UserSchema, "user.db")
        discard(DerivedSchema, "derived.db")

        assertEquals(true, File(folder, "user.db").exists())
        assertEquals(true, File(folder, "derived.db").exists())
    }
}
