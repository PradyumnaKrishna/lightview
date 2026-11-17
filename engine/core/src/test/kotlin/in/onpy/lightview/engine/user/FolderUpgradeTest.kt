// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.user

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import `in`.onpy.lightview.engine.FakeMediaSource
import `in`.onpy.lightview.engine.MutableClock
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.catalog.openUser
import `in`.onpy.lightview.engine.scan.Scanner
import kotlinx.coroutines.test.runTest
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

class FolderUpgradeTest {
    private val clock = MutableClock()

    /**
     * A user.db as an early build left it (user schema 5): its log already holds another
     * device's operations on the library's folders, merged through sync but never folded,
     * since that build didn't know their fields.
     */
    private fun beta08WithFolderOps(key: String): JdbcSqliteDriver =
        beta08With(
            listOf(
                "('t1', 1000, 0, 'tablet', '$key', 'folder', '', 'drive')",
                "('t2', 1000, 1, 'tablet', '$key', 'folderName', '', 'Holidays')",
            ),
        )

    /** A user.db as beta08 left it, its log holding [ops] (rows of `choice_op`, as SQL) received from another device. */
    private fun beta08With(ops: List<String>): JdbcSqliteDriver {
        val file = Files.createTempFile("user", ".db").toFile().apply { deleteOnExit() }
        File("src/main/sqldelight-user/databases/5.db").copyTo(file, overwrite = true)
        val driver = JdbcSqliteDriver("jdbc:sqlite:${file.path}")
        driver.execute(null, "PRAGMA user_version = 5", 0)
        for (op in ops) {
            driver.execute(null, "INSERT INTO choice_op VALUES $op", 0)
            driver.execute(
                null,
                "INSERT INTO sync_received VALUES ('${op.substringAfter("('").substringBefore("'")}')",
                0,
            )
        }
        return driver
    }

    @Test
    fun `a phone upgraded after another device keeps its folders and their files`() =
        runTest {
            val catalog = TestCatalog()
            val folders = catalog.db.librarySourceQueries
            val folder =
                catalog.db.transactionWithResult {
                    folders.insert("drive", "ROOT", "Photos")
                    folders.lastInsertedId().executeAsOne()
                }
            Scanner(catalog.db).scan(folder, FakeMediaSource().apply { put("a.jpg") })
            val key = folderKey("drive", "ROOT")

            val choices = UserData(openUser(beta08WithFolderOps(key)), catalog.db, clock)
            choices.syncMirror()

            assertEquals(
                listOf("Holidays" to true),
                choices.libraryFolders().filter { it.key == key }.map { it.name to it.shown },
            )
            assertEquals(
                1,
                catalog.db.assetQueries
                    .countVisible(folder)
                    .executeAsOne(),
            )
        }

    @Test
    fun `a phone upgraded after its folder was reconnected elsewhere follows the move, keeping its files`() =
        runTest {
            val catalog = TestCatalog()
            val folders = catalog.db.librarySourceQueries
            val folder =
                catalog.db.transactionWithResult {
                    folders.insert("drive", "ROOT", "Photos")
                    folders.lastInsertedId().executeAsOne()
                }
            folders.skip(folder, "private")
            Scanner(catalog.db).scan(folder, FakeMediaSource().apply { put("a.jpg") })
            val from = folderKey("drive", "ROOT")
            val to = folderKey("drive", "MOVED")
            val log =
                listOf(
                    "('t1', 1000, 0, 'tablet', '$from', 'folder', '', 'drive')",
                    "('t2', 1000, 1, 'tablet', '$from', 'folderName', '', 'Holidays')",
                    "('t3', 2000, 0, 'tablet', '$from', 'folder', '', NULL)",
                    "('t4', 2000, 1, 'tablet', '$from', 'movedTo', '', '$to')",
                    "('t5', 2000, 2, 'tablet', '$to', 'folder', '', 'drive')",
                    "('t6', 2000, 3, 'tablet', '$to', 'folderName', '', 'Holidays')",
                )

            val choices = UserData(openUser(beta08With(log)), catalog.db, clock)
            choices.syncMirror()

            assertEquals(
                listOf(to to true),
                choices.libraryFolders().filter { it.key == to || it.key == from }.map { it.key to it.shown },
            )
            val row = folders.all().executeAsList().single { it.id == folder }
            assertEquals("MOVED", row.root)
            assertEquals(listOf("private"), folders.skippedPaths(folder).executeAsList())
            assertEquals(
                1,
                catalog.db.assetQueries
                    .countVisible(folder)
                    .executeAsOne(),
            )
        }
}
