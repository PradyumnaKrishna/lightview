// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.FakeMediaSource
import `in`.onpy.lightview.engine.MutableClock
import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.backup.BackupKey
import `in`.onpy.lightview.engine.backup.BackupLevel
import `in`.onpy.lightview.engine.backup.LibraryBackup
import `in`.onpy.lightview.engine.backup.Passphrase
import `in`.onpy.lightview.engine.budget.DownloadBudget
import `in`.onpy.lightview.engine.user.Fingerprint
import `in`.onpy.lightview.engine.user.Mark
import kotlinx.coroutines.test.runTest
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class CopySyncTest {
    private val drive = FakeAppData()
    private val clock = MutableClock()
    private val passphrase = Passphrase.parse("123456789012345678901234567890")!!
    private val source = FakeMediaSource()
    private val a = Fingerprint("a".repeat(64))

    private inner class Phone(name: String) {
        val library = PipelineHarness(source = source, clock = clock)
        val user = library.catalog.userData(library.user)
        val store = SyncStore(library.user)
        val key =
            assertIs<Joined.Ready>(
                joinLibrary(drive, kept = null, passphrase = passphrase, startWith = BackupKey.derive(passphrase)),
            ).key
        private val device = DeviceInfo(name, name, "test")
        private val budget = DownloadBudget(library.catalog.db, { Long.MAX_VALUE }, clock)
        private val backup = LibraryBackup(library.catalog.db, library.kept, user, library.files, clock)
        val contents = ContentSync(drive, key, user, store, backup, budget, clock)
        val copies = CopySync(drive, key, user, store, backup, budget, device, clock, ZoneOffset.UTC)

        fun choices() = ChoiceSync(drive, key, user, store, device, clock).run()

        suspend fun sendAndForget(vararg names: String) {
            library.indexed(*names)
            choices()
            contents.upload(BackupLevel.Details)
            library.kept.forget(names.map(library::contentKey), library.files::master)
        }

        fun days(days: Int) =
            repeat(days) {
                clock.advance(Duration.ofDays(1))
                backUp(BackupLevel.Details)
            }

        fun backUp(level: BackupLevel = BackupLevel.Data): CopySync.Outcome {
            choices()
            contents.fetch(Long.MIN_VALUE)
            if (level != BackupLevel.Data) contents.upload(level)
            return copies.commit(level)
        }
    }

    @Test
    fun `a new device gets every choice from a copy once the batches it covers are gone`() {
        val phone = Phone("phone")
        phone.user.mark(setOf(a), Mark.Favorite, on = true)
        phone.choices()
        assertIs<CopySync.Outcome.Committed>(phone.backUp())

        val tablet = Phone("tablet")
        tablet.choices()

        assertEquals(setOf(a), tablet.user.marked(setOf(a), Mark.Favorite))
        assertTrue(drive.list().none { phone.key.kindOf(it) == FileKind.Ops })
    }

    private fun Phone.packs() = drive.list().count { key.kindOf(it) == FileKind.Pack }

    @Test
    fun `a pack no copy needs is condemned, survives its first 7 days, then goes`() =
        runTest {
            val phone = Phone("phone")
            phone.sendAndForget("a.jpg")

            phone.days(20)
            assertEquals(1, phone.packs())

            phone.days(2)
            assertEquals(0, phone.packs())
        }

    @Test
    fun `an item another device's kept copy lists is never deleted`() =
        runTest {
            val phone = Phone("phone")
            phone.sendAndForget("a.jpg")
            val tablet = Phone("tablet")
            tablet.library.list()
            tablet.backUp(BackupLevel.Details)

            phone.days(40)

            assertEquals(1, phone.packs())
        }

    @Test
    fun `nothing is deleted while a copy some device names can't be read`() =
        runTest {
            val phone = Phone("phone")
            phone.sendAndForget("a.jpg")
            val tablet = Phone("tablet")
            tablet.backUp()
            drive.list().filter { tablet.key.kindOf(it) == FileKind.Copy }.forEach { drive.delete(it.id) }

            phone.days(40)

            assertEquals(1, phone.packs())
        }

    @Test
    fun `retention keeps the newest of the last 7 days and of the 4 weeks before, and always the newest copy`() {
        val start = Instant.parse("2026-01-01T10:00:00Z")
        val daily = (0L until 60).map { CopySummary(it, start.plus(Duration.ofDays(it)), BackupLevel.Data, 0, 0) }
        // The newest copy, made today by a phone whose clock runs a month ahead.
        val newest = CopySummary(60, start.plus(Duration.ofDays(89)), BackupLevel.Data, 0, 0)
        val now = start.plus(Duration.ofDays(59))

        val kept = Retention.keep(daily + newest, now, ZoneOffset.UTC)

        assertEquals((53L..58L).toSet() + 60L, kept.filter { it >= 53 }.toSet())
        assertEquals(4, kept.count { it < 53 })
    }
}
