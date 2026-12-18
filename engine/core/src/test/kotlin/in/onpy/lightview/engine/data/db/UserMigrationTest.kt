// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.data.db
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import `in`.onpy.lightview.engine.MutableClock
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.data.choices.Mark
import `in`.onpy.lightview.engine.data.choices.UserData
import `in`.onpy.lightview.engine.data.identity.Fingerprint
import java.io.File
import java.nio.file.Files
import java.sql.DriverManager
import java.time.Duration
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class UserMigrationTest {
    private val folder = Files.createTempDirectory("user").toFile()

    @AfterTest
    fun cleanUp() {
        folder.deleteRecursively()
    }

    @Test
    fun `a user database with albums from 0_7_0 loses them and keeps every other choice`() {
        val a = Fingerprint("a".repeat(64))
        val file = File(folder, "user.db")
        File("src/main/sqldelight-user/databases/1.db").copyTo(file)
        DriverManager.getConnection("jdbc:sqlite:${file.path}").use { c ->
            c.createStatement().use {
                it.execute("PRAGMA user_version = ${SquashedSchema.SQUASHED + 1}")
                it.execute("INSERT INTO mark VALUES ('${a.hex}', 'favorite', 1)")
                it.execute("INSERT INTO album VALUES ('goa', 'Goa', NULL, 1, 1)")
                it.execute("INSERT INTO album_item VALUES ('goa', '${a.hex}', 1)")
                it.execute(
                    """
                    INSERT INTO choice_op VALUES
                        ('fav', 1, 0, 'old', '${a.hex}', 'favorite', '', '1'),
                        ('folder', 1, 1, 'old', 'drive:root', 'folder', '', 'drive'),
                        ('album', 1, 2, 'old', 'goa', 'album', '', '1'),
                        ('name', 1, 3, 'old', 'goa', 'name', '', 'Goa'),
                        ('item', 1, 4, 'old', 'goa', 'item', '${a.hex}', '1')
                    """,
                )
            }
        }

        val choices = UserData(openUser(JdbcSqliteDriver("jdbc:sqlite:${file.path}")), TestCatalog().db, MutableClock())
        choices.syncMirror()

        assertEquals(listOf("fav", "folder"), choices.log().map { it.id })
        assertEquals(setOf(a), choices.marked(setOf(a), Mark.Favorite))
    }

    @Test
    fun `items archived before the upgrade count their 30 days from it`() {
        val a = Fingerprint("a".repeat(64))
        val file = File(folder, "user.db")
        File("src/main/sqldelight-user/databases/2.db").copyTo(file)
        DriverManager.getConnection("jdbc:sqlite:${file.path}").use { c ->
            c.createStatement().use {
                it.execute("PRAGMA user_version = ${SquashedSchema.SQUASHED + 2}")
                it.execute("INSERT INTO mark VALUES ('${a.hex}', 'archived', 1)")
            }
        }

        val choices = UserData(openUser(JdbcSqliteDriver("jdbc:sqlite:${file.path}")), TestCatalog().db, MutableClock())

        val monthAgo = System.currentTimeMillis() - Duration.ofDays(30).toMillis()
        assertEquals(emptyList(), choices.archivedBefore(monthAgo))
        assertEquals(listOf(a), choices.archivedBefore(System.currentTimeMillis() + 1000))
    }
}
