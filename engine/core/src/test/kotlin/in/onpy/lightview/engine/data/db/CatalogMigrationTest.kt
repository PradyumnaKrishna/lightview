// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.data.db

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import java.io.File
import java.nio.file.Files
import java.sql.DriverManager
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class CatalogMigrationTest {
    private val folder = Files.createTempDirectory("catalog").toFile()
    private val file = File(folder, "catalog.db")

    @AfterTest
    fun cleanUp() {
        folder.deleteRecursively()
    }

    /** A catalog as 0.9.3 left it, opened by this version. */
    private fun migrated(vararg inserts: String) {
        File("src/main/sqldelight/databases/4.db").copyTo(file)
        DriverManager.getConnection("jdbc:sqlite:${file.path}").use { c ->
            c.createStatement().use { s ->
                s.execute("PRAGMA user_version = ${SquashedSchema.CATALOG_SQUASHED + 4}")
                inserts.forEach(s::execute)
            }
        }
        openCatalog(JdbcSqliteDriver("jdbc:sqlite:${file.path}"))
    }

    private fun rows(sql: String): List<String> =
        DriverManager.getConnection("jdbc:sqlite:${file.path}").use { c ->
            val rows = c.createStatement().executeQuery(sql)
            val columns = 1..rows.metaData.columnCount
            buildList { while (rows.next()) add(columns.joinToString("|") { "${rows.getString(it)}" }) }
        }

    private val folders =
        "INSERT INTO library_source(id, kind, root, display_name) VALUES " +
            "(1, 'drive', 'a', 'A'), (2, 'drive', 'b', 'B'), (3, 'local', 'c', 'C')"
    private val file1 =
        "INSERT INTO source_object(id, source_id, locator, name, parent_path, kind, size, modified_at, " +
            "first_seen_scan, last_seen_scan) VALUES (1, 1, 'f', 'f.jpg', '', 'image', 1, 1, 1, 1)"
    private val asset1 = "INSERT INTO asset VALUES ('x', 1, 'image', 5)"

    @Test
    fun `a catalog from 0_9_3 keeps its folders, what hides in them and their files`() {
        migrated(
            folders,
            file1,
            asset1,
            "INSERT INTO skipped_folder VALUES (1, 'trip')",
            "INSERT INTO source_dir VALUES (1, 'd', 'private')",
            "INSERT INTO excluded_dir VALUES (1, 'd')",
        )

        assertEquals(
            listOf("1|drive|a|A", "2|drive|b|B", "3|local|c|C"),
            rows("SELECT id, kind, root, display_name FROM folder"),
        )
        assertEquals(listOf("1|trip"), rows("SELECT * FROM folder_skipped"))
        assertEquals(
            listOf("1|d|private"),
            rows("SELECT source_id, dir_id, path FROM folder_excluded JOIN folder_dir USING (source_id, dir_id)"),
        )
        assertEquals(
            listOf("x|1"),
            rows("SELECT a.id, so.source_id FROM asset a JOIN source_object so ON so.id = a.source_object_id"),
        )
        assertEquals(emptyList(), rows("PRAGMA foreign_key_check"))
    }

    @Test
    fun `a folder's change feed stays where it was, expired or none at all`() {
        migrated(folders, "INSERT INTO source_feed VALUES (1, 'cursor', 7), (2, NULL, 8)")

        assertEquals(
            listOf("1|cursor|7", "2|null|8", "3|null|null"),
            rows("SELECT id, feed_cursor, feed_checked_at FROM folder ORDER BY id"),
        )
    }

    @Test
    fun `previews asked for again still are, also where no preview was made yet`() {
        migrated(
            "INSERT INTO preview_state VALUES ('kept', 1, 'master', 'kept'), ('again', 1, 'master', 'kept')",
            "INSERT INTO master_again VALUES ('again'), ('new')",
        )

        assertEquals(
            listOf("again|kept|1", "kept|kept|0", "new|null|1"),
            rows("SELECT content_key, master, refetch FROM preview_state ORDER BY content_key"),
        )
    }

    @Test
    fun `people, their faces and what was analysed stay`() {
        migrated(
            "INSERT INTO people_person VALUES ('p', 'Asha', 0, 'k1')",
            "INSERT INTO people_face VALUES ('k1', 'fp', 'c', 1, 2, 3, 4, 0.5, 'p', 'confirmed', 9)",
            "INSERT INTO analysis_target VALUES ('faces', 'faces', 'd', 10, NULL, NULL)",
            "INSERT INTO analysis_state VALUES ('c', 'faces', 'd', 0.9, 1)",
        )

        assertEquals(listOf("p|Asha|0|k1"), rows("SELECT * FROM person"))
        assertEquals(listOf("k1|fp|c|1|2|3|4|0.5|p|confirmed|9"), rows("SELECT * FROM asset_face"))
        assertEquals(listOf("faces|faces|d|10"), rows("SELECT * FROM analysis_target"))
        assertEquals(listOf("c|faces|d"), rows("SELECT * FROM analysis_state"))
    }

    @Test
    fun `a photo keeps its place, and its search document isn't made again`() {
        migrated(
            folders,
            file1,
            asset1,
            "INSERT INTO place VALUES ('1', 'city', 'Panaji', NULL, 9, 'IN', '33', '627')",
            "INSERT INTO asset_place VALUES ('x', 3, 'Panaji', 'Goa', 'India', '1', 'IN', '33', '627')",
            "DELETE FROM search_dirty",
        )

        assertEquals(listOf("x|3|1|IN|33|627"), rows("SELECT * FROM asset_place"))
        assertEquals(emptyList(), rows("SELECT * FROM search_dirty"))
    }
}
