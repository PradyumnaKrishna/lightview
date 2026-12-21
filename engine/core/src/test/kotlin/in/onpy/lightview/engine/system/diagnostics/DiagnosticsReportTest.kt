// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.system.diagnostics
import `in`.onpy.lightview.engine.MutableClock
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.backup.sync.TestSyncDevice
import `in`.onpy.lightview.engine.backup.sync.recoveryKey
import `in`.onpy.lightview.engine.backup.sync.space.FakeAppData
import `in`.onpy.lightview.engine.library.scan.Scanner
import `in`.onpy.lightview.engine.media.tags.testJpeg
import `in`.onpy.lightview.engine.readDetails
import `in`.onpy.lightview.engine.source.FakeMediaSource
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import kotlinx.coroutines.test.runTest
import kotlin.io.path.createTempDirectory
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

    @Test
    fun `the sync section numbers devices, never naming them`() {
        val drive = FakeAppData()
        val clock = MutableClock()
        val phone = TestSyncDevice("Ana's Pixel", drive, clock, recoveryKey())
        val tablet = TestSyncDevice("Bob's tablet", drive, clock, phone.recovery)
        phone.turnOn()
        tablet.turnOn()
        repeat(2) { listOf(phone, tablet).forEach { it.sync() } }

        val text = DiagnosticsReport("Light View test", clock.instant()).sync(tablet.store).toString()

        assertTrue("Device 1:" in text, text)
        assertTrue(listOf("Ana", "Bob", "Pixel", "tablet").none { it in text }, text)
    }

    @Test
    fun `a failure is logged by its classes, never its message`() {
        val log = LogFile(createTempDirectory().toFile())

        log.write(
            'E',
            "stage Details failed",
            IllegalStateException("bad name Holiday Ana/beach.jpg", SourceException(SourceError.Offline, "Ana")),
        )

        val text = log.text()
        assertTrue("IllegalStateException" in text && "SourceException (Offline)" in text, text)
        assertTrue("Ana" !in text, text)
    }

    @Test
    fun `a line keeps no path`() {
        val log = LogFile(createTempDirectory().toFile())

        log.write('W', "search: text won't run: Load model from /data/user/0/app/models/text.onnx failed")

        val text = log.text()
        assertTrue("text won't run" in text && "/data" !in text, text)
    }
}
