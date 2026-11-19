// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.FakeMediaSource
import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.backup.BackupKey
import `in`.onpy.lightview.engine.backup.BackupLevel
import `in`.onpy.lightview.engine.backup.LibraryBackup
import `in`.onpy.lightview.engine.backup.Passphrase
import `in`.onpy.lightview.engine.budget.DownloadBudget
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import kotlinx.coroutines.test.runTest
import java.io.File
import java.io.InputStream
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ContentSyncTest {
    private val drive = FakeAppData()
    private val passphrase = Passphrase.parse("123456789012345678901234567890")!!
    private val source = FakeMediaSource()

    private inner class Phone(
        packBytes: Long = ContentSync.PACK_BYTES,
        data: AppData = drive,
        spanBytes: Long = ContentSync.SPAN_BYTES,
    ) {
        val library = PipelineHarness(source = source)
        var limit = Long.MAX_VALUE
        val budget = DownloadBudget(library.catalog.db, { limit }, library.clock)
        val user = library.catalog.userData(library.user)
        val store = SyncStore(library.user)
        val key =
            assertIs<Joined.Ready>(
                joinLibrary(drive, kept = null, passphrase = passphrase, startWith = BackupKey.derive(passphrase)),
            ).key
        val backup = LibraryBackup(library.catalog.db, library.kept, user, library.files, library.clock)
        val contents =
            ContentSync(data, key, user, store, backup, budget, library.clock, packBytes, spanBytes = spanBytes)

        fun choices() = ChoiceSync(drive, key, user, store, DeviceInfo("phone", "phone", "test"), library.clock).run()

        fun sync(level: BackupLevel = BackupLevel.Details, stopped: () -> Boolean = { false }): ContentSync.Report {
            choices()
            val fetched = contents.fetch(Long.MIN_VALUE, stopped = stopped)
            return if (level == BackupLevel.Data) fetched else contents.upload(level, stopped)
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
    fun `a stage asks for choices before packing or reading originals by a view older than FRESH, once per FRESH`() {
        val view = Phone().let { PackView(it.store, it.backup) }
        val now = Instant.now()

        assertFalse(view.stale(read = now.minus(PackView.FRESH).plusSeconds(1), now))
        assertTrue(view.stale(read = now.minus(PackView.FRESH), now))
        // Choices couldn't run: the stage goes on with the view it has until FRESH has passed again.
        assertFalse(view.stale(read = now.minus(PackView.FRESH), now.plusSeconds(60)))
        assertTrue(view.stale(read = null, now.plus(PackView.FRESH)))
    }

    @Test
    fun `a cancelled run keeps the packs it sent, and the next sends only the rest`() =
        runTest {
            val phone = Phone(packBytes = 1)
            phone.library.indexed("a.jpg", "b.jpg", "c.jpg")
            // Asked before each pack: the second ask stops the run.
            var asked = 0

            val cancelled = phone.sync(stopped = { asked++ >= 1 })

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

            // Once the first pack is sent (asked before the second), today has no room left.
            var asked = 0
            val report =
                phone.sync(stopped = {
                    if (asked++ == 1) phone.limit = phone.budget.usedToday()
                    false
                })

            assertTrue(report.budgetSpent)
            assertEquals(1, report.sent)
        }

    @Test
    fun `a fetch cut off part-way counts only the bytes received`() =
        runTest {
            val phone = Phone()
            phone.library.indexed("a.jpg", "b.jpg")
            phone.sync()
            val cutOff =
                object : AppData by drive {
                    override fun open(id: String, range: LongRange): InputStream =
                        cutAfter(drive.open(id, range), bytes = 100)
                }

            val tablet = Phone(data = cutOff)
            tablet.library.list()
            tablet.choices()
            assertFailsWith<SourceException> { tablet.contents.fetch(Long.MIN_VALUE) }

            assertEquals(100, tablet.budget.usedToday())
        }

    @Test
    fun `a fetch whose pack is gone counts nothing`() =
        runTest {
            val phone = Phone()
            phone.library.indexed("a.jpg")
            phone.sync()
            val tablet = Phone()
            tablet.library.list()
            tablet.choices()
            tablet.store.packs().forEach { drive.delete(tablet.store.fileNamed(tablet.key.nameOf(it.name.name))!!) }

            tablet.contents.fetch(Long.MIN_VALUE)

            assertEquals(0, tablet.budget.usedToday())
        }

    @Test
    fun `after a restart, an upload sends nothing into a library marked deleted`() =
        runTest {
            val phone = Phone()
            phone.library.indexed("a.jpg")
            Deletion.write(drive, phone.key.libraryId, "tablet", phone.library.clock.instant())
            phone.choices()
            val before = drive.names

            // A new process: nothing in memory says the library was deleted.
            val restarted =
                ContentSync(
                    drive,
                    phone.key,
                    phone.user,
                    SyncStore(phone.library.user),
                    phone.backup,
                    phone.budget,
                    phone.library.clock,
                )
            restarted.upload(BackupLevel.Details)

            assertEquals(before, drive.names)
        }

    @Test
    fun `a fetch in a library marked deleted finds nothing damaged`() =
        runTest {
            val phone = Phone()
            phone.library.indexed("a.jpg")
            phone.sync()
            val tablet = Phone()
            tablet.library.list()
            tablet.choices()
            Deletion.write(drive, tablet.key.libraryId, "phone", tablet.library.clock.instant())
            drive.list().filter { Deletion.libraryOf(it.name) == null }.forEach { drive.delete(it.id) }
            tablet.choices()

            assertEquals(0, tablet.contents.fetch(Long.MIN_VALUE).damaged)
        }

    @Test
    fun `an upload that fails counts only what Drive accepted`() =
        runTest {
            val failing =
                object : AppData by drive {
                    override fun create(
                        name: String,
                        content: File,
                        properties: Map<String, String>,
                        sent: (bytes: Long) -> Unit,
                    ): String {
                        sent(1000)
                        throw SourceException(SourceError.Offline, "connection lost")
                    }
                }
            val phone = Phone(data = failing)
            phone.library.indexed("a.jpg")
            phone.choices()

            assertFailsWith<SourceException> { phone.contents.upload(BackupLevel.Details) }

            assertEquals(1000, phone.budget.usedToday())
        }

    @Test
    fun `no read of a pack is longer than a span`() =
        runTest {
            val phone = Phone()
            phone.library.indexed("a.jpg", "b.jpg", "c.jpg")
            phone.sync()
            val longest = phone.store.items().maxOf { it.length }
            val ranges = mutableListOf<LongRange>()
            val watched =
                object : AppData by drive {
                    override fun open(id: String, range: LongRange): InputStream {
                        ranges += range
                        return drive.open(id, range)
                    }
                }

            val tablet = Phone(data = watched, spanBytes = longest)
            tablet.library.list()
            tablet.sync(BackupLevel.Data)

            assertTrue(ranges.size > 1)
            assertTrue(ranges.all { it.last - it.first + 1 <= longest })
        }

    private fun cutAfter(input: InputStream, bytes: Int) =
        object : InputStream() {
            var left = bytes

            override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 0xff }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (left <= 0) throw SourceException(SourceError.Offline, "connection lost")
                return input.read(b, off, minOf(len, left)).also { if (it > 0) left -= it }
            }
        }
}
