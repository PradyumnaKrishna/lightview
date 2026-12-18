// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup.sync

import `in`.onpy.lightview.engine.FakeMediaSource
import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.backup.file.BackupLevel
import `in`.onpy.lightview.engine.backup.file.LibraryBackup
import `in`.onpy.lightview.engine.backup.sync.crypto.DataKey
import `in`.onpy.lightview.engine.backup.sync.format.DeviceInfo
import `in`.onpy.lightview.engine.backup.sync.format.ItemKind
import `in`.onpy.lightview.engine.backup.sync.format.read
import `in`.onpy.lightview.engine.backup.sync.space.AppData
import `in`.onpy.lightview.engine.backup.sync.space.FakeAppData
import `in`.onpy.lightview.engine.backup.sync.state.SyncStore
import `in`.onpy.lightview.engine.common.Today
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.budget.DownloadBudget
import kotlinx.coroutines.test.runTest
import java.io.File
import java.io.InputStream
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ContentSyncTest {
    private val drive = FakeAppData()
    private val libraryKey = DataKey.random()
    private val source = FakeMediaSource()

    private inner class Phone(
        packBytes: Long = ContentSync.PACK_BYTES,
        data: AppData = drive,
        spanBytes: Long = ContentSync.SPAN_BYTES,
    ) {
        val library = PipelineHarness(source = source)
        var limit = Long.MAX_VALUE
        val budget = DownloadBudget(library.catalog.db, { limit }, Today(library.clock))
        val user = library.catalog.userData(library.user)
        val store = SyncStore(library.user)
        val key = libraryKey
        val backup =
            LibraryBackup(library.catalog.db, library.kept, user, library.files, library.clock, library.store::forget)
        val contents =
            ContentSync(data, key, store, backup, budget, library.clock, packBytes, spanBytes = spanBytes)

        fun choices() = ChoiceSync(drive, key, user, store, DeviceInfo("phone", "phone", "test"), library.clock).run()

        fun sync(level: BackupLevel = BackupLevel.Details, keepGoing: () -> Boolean = { true }): ContentSync.Report {
            choices()
            val fetched = contents.fetch(Long.MIN_VALUE, keepGoing = keepGoing)
            return if (level == BackupLevel.Data) fetched else contents.upload(level, keepGoing)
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
    fun `previews fetched alone wait for their content's details, and come once those are kept`() =
        runTest {
            val phone = Phone()
            phone.library.indexed("a.jpg")
            phone.sync(BackupLevel.Complete)

            val tablet = Phone()
            tablet.library.list()
            tablet.choices()
            val previews = setOf(ItemKind.Preview)

            assertTrue(tablet.contents.wanted(Long.MIN_VALUE, kinds = previews).isEmpty())
            tablet.contents.fetch(Long.MIN_VALUE, kinds = setOf(ItemKind.Details))
            tablet.contents.fetch(Long.MIN_VALUE, kinds = previews)
            assertTrue(tablet.contents.wanted(Long.MIN_VALUE).isEmpty())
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
    fun `a view read or asked for within FRESH is fresh, so an ask Choices couldn't answer counts`() {
        val now = Instant.now()
        val old = now.minus(PackView.FRESH)

        assertTrue(PackView.fresh(read = old.plusSeconds(1), asked = null, now))
        assertFalse(PackView.fresh(read = old, asked = null, now))
        assertTrue(PackView.fresh(read = old, asked = now.minusSeconds(60), now))
        assertFalse(PackView.fresh(read = null, asked = null, now))
    }

    @Test
    fun `a cancelled run keeps the packs it sent, and the next sends only the rest`() =
        runTest {
            val phone = Phone(packBytes = 1)
            phone.library.indexed("a.jpg", "b.jpg", "c.jpg")
            // Asked before each pack: the second ask stops the run.
            var asked = 0

            val cancelled = phone.sync(keepGoing = { asked++ < 1 })

            assertTrue(cancelled.stopped)
            assertEquals(1, cancelled.sent)
            assertEquals(2, phone.sync().sent)
        }

    @Test
    fun `uploads stop at the daily limit`() =
        runTest {
            val phone = Phone(packBytes = 1)
            phone.library.indexed("a.jpg", "b.jpg")

            // Once the first pack is sent (asked before the second), today has no room left.
            var asked = 0
            val report =
                phone.sync(keepGoing = {
                    if (asked++ == 1) phone.limit = phone.budget.usedToday()
                    true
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
                    override fun open(id: String, range: LongRange): InputStream? =
                        drive.open(id, range)?.let { cutAfter(it, bytes = 100) }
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
                    override fun open(id: String, range: LongRange): InputStream? {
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
