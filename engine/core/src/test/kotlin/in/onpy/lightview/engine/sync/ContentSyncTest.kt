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
        private val key =
            assertIs<Joined.Ready>(
                joinLibrary(drive, kept = null, passphrase = passphrase, startWith = BackupKey.derive(passphrase)),
            ).key
        private val contents =
            ContentSync(
                drive,
                key,
                user,
                LibraryBackup(library.catalog.db, library.kept, user, library.files, library.clock),
                budget,
                packBytes,
            )

        fun sync(
            level: BackupLevel = BackupLevel.Details,
            progress: (Int, Int) -> Unit = { _, _ -> },
            stopped: () -> Boolean = { false },
        ): ContentSync.Report {
            ChoiceSync(drive, key, user, "phone", library.clock).run()
            val fetched = contents.fetch(previews = true, progress, stopped)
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
            tablet.sync(BackupLevel.Data)
            tablet.library.list()
            val opens = source.opens
            tablet.library.readDetails()

            assertEquals(opens, source.opens)
        }

    // An early build reads every file named like a choice file, packs included, past the daily limit.
    @Test
    fun `packs are not named like choice files`() =
        runTest {
            val phone = Phone()
            phone.library.indexed("a.jpg")
            phone.sync()

            val packs = drive.list().filter(ContentSync::isPack)
            assertTrue(packs.isNotEmpty())
            assertTrue(packs.none { Regex("[0-9a-f]{64}").matches(it.name) })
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
