// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.diagnostics

import `in`.onpy.lightview.engine.FakeMediaSource
import `in`.onpy.lightview.engine.MutableClock
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.metadata.testJpeg
import `in`.onpy.lightview.engine.noZones
import `in`.onpy.lightview.engine.readDetails
import `in`.onpy.lightview.engine.scan.Scanner
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.testKept
import kotlinx.coroutines.test.runTest
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertTrue

class DiagnosticsReportTest {
    @Test
    fun `the report names no file or folder of the library`() =
        runTest {
            val catalog = TestCatalog()
            val clock = MutableClock()
            val source = FakeMediaSource()
            source.put("Holiday Ana/beach-with-ana.jpg", testJpeg("2025:07:14 10:00:00"))
            source.put("Holiday Ana/not-a-photo-bob.heic", ByteArray(4_000) { 7 })
            source.put("Private Bob/secret.jpg", testJpeg("2025:07:15 10:00:00"))
            source.unreadableDirs += "Private Bob"
            source.failingReads["Holiday Ana/beach-with-ana.jpg"] = SourceError.ReadFailed
            Scanner(catalog.db, clock).scan(catalog.sourceId, source)
            readDetails(catalog, source, clock = clock)
            // A parser's message may quote the file's own bytes, such as a name in its XMP: never reported.
            catalog.driver.execute(
                null,
                "UPDATE processing_state SET error = 'XMPException: bad <dc:creator>Ana</dc:creator>' WHERE error IS NOT NULL",
                0,
            )

            val text =
                DiagnosticsReport("Light View test", clock.instant())
                    .catalog(catalog.db, previewsSince = Long.MIN_VALUE)
                    .toString()

            assertTrue("ReadFailed" in text && "Unknown: 1" in text, text)
            val names = listOf("Holiday", "Ana", "Bob", "beach", "secret", "not-a-photo", "Fixtures", "/fixtures")
            assertTrue(names.none { it in text }, text)
        }
}
