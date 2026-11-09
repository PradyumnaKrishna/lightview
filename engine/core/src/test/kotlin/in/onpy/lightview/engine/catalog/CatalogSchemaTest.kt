// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.catalog

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import java.io.File
import java.sql.DriverManager
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFailsWith

/**
 * A catalog from before the squash is refused rather than misread: earlier builds converted every
 * one, and only catalogs they or later builds wrote are opened. The snapshot is the last schema
 * (version 18) left on phones.
 */
class CatalogSchemaTest {
    private val file = File.createTempFile("catalog-18", ".db")

    @AfterTest
    fun cleanUp() {
        file.delete()
    }

    @Test
    fun `a catalog from before the squash is refused, not guessed at`() {
        javaClass.getResourceAsStream("/catalog-legacy/18.db")!!.use { input ->
            file.outputStream().use { input.copyTo(it) }
        }
        DriverManager.getConnection("jdbc:sqlite:${file.path}").use { c ->
            c.createStatement().use { it.execute("PRAGMA user_version = 18") }
        }

        assertFailsWith<IllegalStateException> { openCatalog(JdbcSqliteDriver("jdbc:sqlite:${file.path}")) }
    }
}
