// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.kept

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import `in`.onpy.lightview.engine.FakeMediaSource
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.catalog.openKept
import `in`.onpy.lightview.engine.metadata.MetadataProcessor
import `in`.onpy.lightview.engine.noZones
import `in`.onpy.lightview.engine.scan.Scanner
import `in`.onpy.lightview.engine.user.Fingerprint
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class KeptContentTest {
    @Test
    fun `dumps kept before the content mapping are mapped from their kept first block`() =
        runTest {
            val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
            val kept = openKept(driver)
            val catalog = TestCatalog()
            val source = FakeMediaSource().apply { put("a.jpg", size = 200_000) }
            Scanner(catalog.db).scan(catalog.sourceId, source)
            MetadataProcessor(catalog.db, kept, catalog.userData(), noZones).process(catalog.sourceId, source, null)
            val fingerprint =
                catalog.db.assetMetadataQueries
                    .fingerprintsOf(listOf(catalog.assetAt("a.jpg")!!.id))
                    .executeAsOne()
                    .fingerprint!!
            // As kept by a version before the mapping existed.
            driver.execute(null, "DELETE FROM content", 0)

            val mapped = KeptContent(kept).backfill()

            assertEquals(1, mapped)
            assertEquals("a.jpg|200000|1704067200000", KeptContent(kept).idFor(Fingerprint(fingerprint)))
        }
}
