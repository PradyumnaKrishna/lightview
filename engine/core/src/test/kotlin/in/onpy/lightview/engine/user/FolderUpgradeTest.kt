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
    private fun beta08WithFolderOps(key: String): JdbcSqliteDriver {
        val file = Files.createTempFile("user", ".db").toFile().apply { deleteOnExit() }
        File("src/main/sqldelight-user/databases/5.db").copyTo(file, overwrite = true)
        val driver = JdbcSqliteDriver("jdbc:sqlite:${file.path}")
        for (sql in listOf(
            "PRAGMA user_version = 5",
            "INSERT INTO choice_op VALUES ('t1', 1000, 0, 'tablet', '$key', 'folder', '', 'drive')",
            "INSERT INTO choice_op VALUES ('t2', 1000, 1, 'tablet', '$key', 'folderName', '', 'Holidays')",
            "INSERT INTO sync_received VALUES ('t1'), ('t2')",
        )) {
            driver.execute(null, sql, 0)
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
}
