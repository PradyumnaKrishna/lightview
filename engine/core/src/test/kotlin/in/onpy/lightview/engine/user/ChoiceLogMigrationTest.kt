// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.user

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import `in`.onpy.lightview.engine.catalog.openUser
import kotlin.test.Test
import kotlin.test.assertEquals

class ChoiceLogMigrationTest {
    /** A user.db as version 1 wrote it, as an older backup or one from before the choice log holds it. */
    private fun version1(): JdbcSqliteDriver {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        for (sql in listOf(
            "CREATE TABLE mark (fingerprint TEXT NOT NULL, kind TEXT NOT NULL, marked_at INTEGER NOT NULL, PRIMARY KEY (fingerprint, kind))",
            "CREATE TABLE album (id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, cover TEXT, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL)",
            "CREATE TABLE album_item (album_id TEXT NOT NULL REFERENCES album(id) ON DELETE CASCADE, fingerprint TEXT NOT NULL, added_at INTEGER NOT NULL, PRIMARY KEY (album_id, fingerprint))",
            "CREATE TABLE generation (id INTEGER NOT NULL PRIMARY KEY, value INTEGER NOT NULL)",
            "INSERT INTO generation VALUES (0, 0)",
            "INSERT INTO mark VALUES ('f1', 'favorite', 100), ('f2', 'hidden', 200)",
            "INSERT INTO album VALUES ('a1', 'Goa', 'f1', 300, 400)",
            "INSERT INTO album_item VALUES ('a1', 'f1', 350), ('a1', 'f3', 360)",
            "PRAGMA user_version = 1",
        )) {
            driver.execute(null, sql, 0)
        }
        return driver
    }

    private fun ids(driver: JdbcSqliteDriver): List<String> =
        driver
            .executeQuery(null, "SELECT id FROM choice_op ORDER BY id", { cursor ->
                QueryResult.Value(buildList { while (cursor.next().value) add(cursor.getString(0)!!) })
            }, 0)
            .value

    @Test
    fun `every choice kept before the log becomes one operation, and the choices stay`() {
        val driver = version1()
        val user = openUser(driver)

        assertEquals(
            listOf(
                "v1:album:a1::300",
                "v1:cover:a1::400",
                "v1:favorite:f1::100",
                "v1:hidden:f2::200",
                "v1:item:a1:f1:350",
                "v1:item:a1:f3:360",
                "v1:name:a1::400",
            ),
            ids(driver),
        )
        assertEquals(
            2,
            user.userQueries
                .marks()
                .executeAsList()
                .size,
        )
        assertEquals(
            "Goa",
            user.userQueries
                .album("a1")
                .executeAsOne()
                .name,
        )
    }
}
