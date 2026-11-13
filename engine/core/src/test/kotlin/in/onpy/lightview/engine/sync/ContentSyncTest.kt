// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.FakeMediaSource
import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.backup.BackupKey
import `in`.onpy.lightview.engine.backup.BackupLevel
import `in`.onpy.lightview.engine.backup.LibraryBackup
import `in`.onpy.lightview.engine.backup.Passphrase
import `in`.onpy.lightview.engine.budget.DownloadBudget
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ContentSyncTest {
    private val drive = FakeAppData()
    private val passphrase = Passphrase.parse("123456789012345678901234567890")!!
    private val source = FakeMediaSource()

    /** One install over the shared library [source] and [drive], with its own daily [limit]. */
    private inner class Phone(packBytes: Long = ContentSync.PACK_BYTES) {
        val library = PipelineHarness(source = source)
        var limit = Long.MAX_VALUE
        val budget = DownloadBudget(library.catalog.db, { limit }, library.clock)
        private val user = library.catalog.userData(library.user)
        val store = SyncStore(library.user)
        val key =
            assertIs<Joined.Ready>(
                joinLibrary(drive, kept = null, passphrase = passphrase, startWith = BackupKey.derive(passphrase)),
            ).key
        val contents =
            ContentSync(
                drive,
                key,
                user,
                store,
                LibraryBackup(library.catalog.db, library.kept, user, library.files, library.clock),
                budget,
                library.clock,
                packBytes,
            )

        fun choices() = ChoiceSync(drive, key, user, store, DeviceInfo("phone", "phone", "test"), library.clock).run()

        fun sync(
            level: BackupLevel = BackupLevel.Details,
            progress: (Int, Int) -> Unit = { _, _ -> },
            stopped: () -> Boolean = { false },
        ): ContentSync.Report {
            choices()
            val fetched = contents.fetch(Long.MIN_VALUE, progress = progress, stopped = stopped)
            return if (level == BackupLevel.Data) fetched else contents.upload(level, progress, stopped)
        }
    }

    @Test
    fun `a phone's details reach a new phone through Drive, which then reads no original for them`() =
        runTest {
            val phone = Phone()
            phone.library.indexed("a.jpg", "b.jpg")
            phone.sync()

            val tablet = Phone()
            tablet.library.list()
            tablet.sync(BackupLevel.Data)
            val opens = source.opens
            tablet.library.readDetails()

            assertEquals(opens, source.opens)
        }

    @Test
    fun `details an index lists are not read from originals while they wait to be fetched`() =
        runTest {
            val phone = Phone()
            phone.library.indexed("a.jpg")
            phone.sync()

            val tablet = Phone()
            tablet.library.list()
            tablet.choices()
            val opens = source.opens
            tablet.library.readDetails(leave = tablet.contents.covered())

            assertEquals(opens, source.opens)
        }

    @Test
    fun `a device that takes previews only when opened downloads none`() =
        runTest {
            val phone = Phone()
            phone.library.indexed("a.jpg", "b.jpg")
            phone.sync(BackupLevel.Complete)

            val tablet = Phone()
            tablet.library.list()
            tablet.choices()
            val details =
                tablet.store
                    .items()
                    .filter { it.kind == ItemKind.Details }
                    .sumOf { it.length }
            val before = drive.bytesRead
            tablet.contents.fetch(previewsSince = Long.MAX_VALUE)

            assertEquals(details, drive.bytesRead - before)
        }

    @Test
    fun `a content another device already put in Drive is not uploaded again`() =
        runTest {
            val phone = Phone()
            phone.library.indexed("a.jpg")
            phone.sync()
            val tablet = Phone()
            tablet.library.indexed()

            assertEquals(0, tablet.sync().sent)
        }

    @Test
    fun `a cancelled run keeps the packs it sent, and the next sends only the rest`() =
        runTest {
            val phone = Phone(packBytes = 1)
            phone.library.indexed("a.jpg", "b.jpg", "c.jpg")
            var sent = 0

            val cancelled = phone.sync(progress = { done, _ -> sent = done }, stopped = { sent >= 1 })

            assertTrue(cancelled.stopped)
            assertEquals(1, cancelled.sent)
            assertEquals(2, phone.sync().sent)
        }

    /** A plain entry of a build before this layout, `device-<stream>.json`, as anyone with the token could write. */
    private fun plainEntry(stream: String, name: String, lastSeen: java.time.Instant) =
        drive.create(
            "device-$stream.json",
            ByteArray(0),
            mapOf(
                "format" to "lightview-device",
                "version" to "2",
                "device" to stream,
                "name" to name,
                "lastSeen" to lastSeen.toString(),
            ),
        )

    // An older build reads every hex-named file as choices: it would download each pack past its limit.
    @Test
    fun `nothing is sent while a device of an older build is in use`() =
        runTest {
            val phone = Phone()
            phone.library.indexed("a.jpg")
            // The older build's own choices, sealed: only a key holder writes them.
            drive.createSealed(
                phone.key,
                Logical.ops("tab", 0),
                """{"format":"lightview-choice-batch","version":2,"readVersion":1,"stream":"tab","ops":[]}"""
                    .toByteArray(),
            )
            plainEntry("tab", "Galaxy Tab", phone.library.clock.instant())

            val report = phone.sync()

            assertEquals("Galaxy Tab", report.heldBack)
            assertEquals(0, report.sent)
        }

    @Test
    fun `a plain entry of a device that never synced a choice here holds nothing back`() =
        runTest {
            val phone = Phone()
            phone.library.indexed("a.jpg")
            plainEntry("forged", "Galaxy Tab", phone.library.clock.instant())

            val report = phone.sync()

            assertEquals(null, report.heldBack)
        }

    @Test
    fun `uploads stop at the daily limit`() =
        runTest {
            val phone = Phone(packBytes = 1)
            phone.library.indexed("a.jpg", "b.jpg")

            // Once the first pack is sent, today has no room left.
            val report = phone.sync(progress = { done, _ -> if (done == 1) phone.limit = phone.budget.usedToday() })

            assertTrue(report.budgetSpent)
            assertEquals(1, report.sent)
        }
}
