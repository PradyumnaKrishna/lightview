// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.data.db

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import `in`.onpy.lightview.engine.derived.db.DerivedDatabase
import java.io.File
import java.nio.file.Files
import java.sql.DriverManager
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class DerivedMigrationTest {
    private val folder = Files.createTempDirectory("derived").toFile()
    private val file = File(folder, "derived.db")

    @AfterTest
    fun cleanUp() {
        folder.deleteRecursively()
    }

    /** What 0.9.3 found, opened by this version. */
    private fun migrated(vararg inserts: String): DerivedDatabase {
        File("src/main/sqldelight-derived/databases/3.db").copyTo(file)
        DriverManager.getConnection("jdbc:sqlite:${file.path}").use { c ->
            c.createStatement().use { s ->
                s.execute("PRAGMA user_version = ${SquashedSchema.SQUASHED + 3}")
                inserts.forEach(s::execute)
            }
        }
        return openDerived(JdbcSqliteDriver("jdbc:sqlite:${file.path}"))
    }

    private fun face(id: Long, content: String) =
        "INSERT INTO face VALUES ($id, '$content', 1, 2, 3, 4, '1,2,3,4,5,6,7,8,9,10', 0.9, 80, 50, 0.1, 0.2, 'finder')"

    private fun DerivedDatabase.newFace(content: String): Long =
        derivedQueries.transactionWithResult {
            derivedQueries.putFace(null, content, 1, 2, 3, 4, 0.9, 80, 50.0, 0.1, 0.2, "finder", null)
            derivedQueries.lastFaceId().executeAsOne()
        }

    @Test
    fun `faces keep their IDs, quality, vectors, neighbours and groups`() {
        val q =
            migrated(
                face(4, "a"),
                "INSERT INTO face_vector VALUES (4, 'comparer', x'0102', 0.5, 30)",
                "INSERT INTO face_near VALUES (4, 'comparer', x'03')",
                "INSERT INTO face_group VALUES (4, 7)",
                "INSERT INTO image_vector VALUES ('a', 'encoder', 1, x'04', 0.5)",
            ).derivedQueries

        val row = q.faceRows("comparer").executeAsOne()
        assertEquals(
            listOf<Any?>(4L, "a", 80L, 50.0, 30.0),
            listOf(row.id, row.content_key, row.size, row.sharpness, row.norm),
        )
        assertContentEquals(byteArrayOf(1, 2), q.faceVectors("comparer").executeAsOne().vector)
        assertContentEquals(byteArrayOf(3), q.nearLists("comparer").executeAsOne().near)
        assertEquals(4L to 7L, q.groups().executeAsOne().let { it.face_id to it.group_id })
        assertContentEquals(byteArrayOf(4), q.imageVectorsOfSet("encoder", 1).executeAsOne().vector)
    }

    @Test
    fun `a gone face's ID is never given again`() {
        val db = migrated(face(4, "a"), face(9, "b"), "DELETE FROM face WHERE id = 9")

        assertEquals(
            listOf(4L),
            db.derivedQueries
                .boxesOf("a")
                .executeAsList()
                .map { it.id },
        )
        assertEquals(true, db.newFace("c") > 9)
        assertEquals(2, db.derivedQueries.faceCount().executeAsOne())
    }

    @Test
    fun `only the failures noted to look at once more are forgotten`() {
        val db =
            migrated(
                "INSERT INTO analysis VALUES ('done', 'faces', 'd', 'done', 1, 0.9, 1)",
                "INSERT INTO analysis VALUES ('failed', 'faces', 'd', 'failed', 1, NULL, NULL)",
                "INSERT INTO analysis VALUES ('noted', 'faces', 'd', 'failed', 1, NULL, NULL)",
                "INSERT INTO retry_once VALUES ('noted'), ('done')",
            )

        assertEquals(
            setOf("done", "failed"),
            db.derivedQueries
                .analyses()
                .executeAsList()
                .mapTo(HashSet()) { it.content_key },
        )
    }
}
