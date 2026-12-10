// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.FakeMediaSource
import `in`.onpy.lightview.engine.MutableClock
import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.backup.BackupLevel
import `in`.onpy.lightview.engine.backup.LibraryBackup
import `in`.onpy.lightview.engine.budget.DownloadBudget
import `in`.onpy.lightview.engine.user.Fingerprint
import `in`.onpy.lightview.engine.user.Mark
import `in`.onpy.lightview.engine.user.UserData
import `in`.onpy.lightview.engine.user.logOldAlbum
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
    private val libraryKey = DataKey.random()
    private val source = FakeMediaSource()
    private val a = Fingerprint("a".repeat(64))

    private inner class Phone(name: String) {
        val library = PipelineHarness(source = source, clock = clock)
        val user = library.catalog.userData(library.user)
        val store = SyncStore(library.user)
        val key = libraryKey
        private val device = DeviceInfo(name, name, "test")
        private val budget = DownloadBudget(library.catalog.db, { Long.MAX_VALUE }, clock)
        private val backup =
            LibraryBackup(library.catalog.db, library.kept, user, library.files, clock, library.store::forget)
        val contents = ContentSync(drive, key, store, backup, budget, clock)

        var head: String? = null
        val copies get() = CopySync(drive, key, user, store, backup, budget, device, clock, ZoneOffset.UTC, head = head)

        fun choices(key: DataKey = this.key) = ChoiceSync(drive, key, user, store, device, clock).run()

        fun copyUnder(newer: DataKey): String {
            val copy = drive.list().single { key.kindOf(it) == FileKind.Copy }
            val opened = assertIs<DataKey.Opened.Open>(key.open(copy.name, drive.read(copy.id, Long.MAX_VALUE)!!))
            drive.update(copy.id, newer.seal(opened.logical, opened.plain))
            return copy.id
        }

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

    @Test
    fun `a copy an older build made with albums brings every other choice`() {
        val phone = Phone("phone")
        phone.user.mark(setOf(a), Mark.Favorite, on = true)
        phone.library.user.logOldAlbum(a, clock.millis())
        phone.choices()
        assertIs<CopySync.Outcome.Committed>(phone.backUp())

        val tablet = Phone("tablet")
        tablet.choices()

        assertEquals(setOf(a), tablet.user.marked(setOf(a), Mark.Favorite))
        assertTrue(tablet.user.log().none { it.field in UserData.RETIRED })
    }

    @Test
    fun `a peer's copy under a key not held yet is read once, and other peers' choices still come in`() {
        val b = Fingerprint("b".repeat(64))
        val phone = Phone("phone")
        phone.user.mark(setOf(a), Mark.Favorite, on = true)
        phone.backUp()
        val copy = phone.copyUnder(phone.key.rotated())
        val laptop = Phone("laptop")
        laptop.user.mark(setOf(b), Mark.Favorite, on = true)
        laptop.backUp()
        val readBefore = drive.reads[copy] ?: 0

        val tablet = Phone("tablet")
        repeat(2) { tablet.choices() }

        assertEquals(setOf(b), tablet.user.marked(setOf(a, b), Mark.Favorite))
        assertEquals(1, drive.reads.getValue(copy) - readBefore)
    }

    @Test
    fun `a peer's copy that can be read only later brings its choices then`() {
        val phone = Phone("phone")
        phone.user.mark(setOf(a), Mark.Favorite, on = true)
        phone.backUp()
        val newer = phone.key.rotated()
        phone.copyUnder(newer)
        val tablet = Phone("tablet")
        tablet.choices()

        tablet.choices(newer)

        assertEquals(setOf(a), tablet.user.marked(setOf(a), Mark.Favorite))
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
    fun `a copy and a pack an upload cut short are swept by their writer, never another device's`() {
        val phone = Phone("phone")
        val tablet = Phone("tablet")
        phone.backUp()
        tablet.backUp()
        // Uploads Drive took whose next step never came: a copy no entry lists, packs with no index.
        val phoneStream = phone.store.stream()
        val tabletStream = tablet.store.stream()
        val orphans =
            listOf(
                drive.createSealed(phone.key, Logical.copy(phoneStream, phone.store.nextEntrySeq()), ByteArray(1)),
                drive.createSealed(phone.key, Logical.pack(phoneStream, phone.store.nextPack()), ByteArray(1)),
            )
        val others = drive.createSealed(tablet.key, Logical.pack(tabletStream, tablet.store.nextPack()), ByteArray(1))

        clock.advance(Duration.ofDays(1))
        phone.backUp()

        assertTrue(orphans.none { drive.file(it) != null })
        assertTrue(drive.file(others) != null)
    }

    @Test
    fun `a removed device that comes back doesn't keep packs from being collected`() =
        runTest {
            val phone = Phone("phone")
            val tablet = Phone("tablet")
            tablet.backUp()
            phone.choices()
            DeviceEntries(drive, phone.key, phone.store, DeviceInfo("phone", "phone", "test"), clock)
                .remove(tablet.store.stream())
            // Still in use: its entry is written again, its copies gone.
            clock.advance(Duration.ofHours(7))
            tablet.choices()

            phone.sendAndForget("a.jpg")
            phone.days(22)

            assertEquals(0, phone.packs())
        }

    @Test
    fun `a removed device's packs no copy lists are collected by one member, once its removal stands`() =
        runTest {
            val phone = Phone("phone")
            val tablet = Phone("tablet")
            tablet.sendAndForget("a.jpg")
            phone.backUp()
            phone.removes(tablet, members = listOf(phone))

            phone.days(25)
            assertEquals(1, phone.packs())

            phone.days(20)
            assertEquals(0, phone.packs())
        }

    @Test
    fun `a removed device's packs are collected by the next member when the lowest isn't seen for 30 days`() =
        runTest {
            // Both seen once; the member with the lowest stream then never runs again.
            val (gone, phone) =
                listOf(Phone("one"), Phone("two"))
                    .onEach { it.choices() }
                    .sortedBy { it.store.stream() }
            val tablet = Phone("tablet")
            tablet.sendAndForget("a.jpg")
            phone.backUp()
            phone.removes(tablet, members = listOf(gone, phone))

            phone.days(45)
            assertEquals(0, phone.packs())
        }

    private fun Phone.removes(tablet: Phone, members: List<Phone>) {
        val tabletStream = tablet.store.stream()
        DeviceEntries(drive, key, store, DeviceInfo("phone", "phone", "test"), clock).remove(tabletStream)
        val recovery = recoveryKey()
        val genesis = Epoch.genesis(key, recovery.key)
        val removal =
            Epoch.make(
                genesis,
                store.stream(),
                DeviceKeys.random(),
                key,
                recovery,
                at = null,
                removed = setOf(tabletStream),
                members =
                    members.map {
                        val signer = DeviceKeys.random()
                        Member(it.store.stream(), signer.signKey, signer.boxKey)
                    },
            )
        listOf(genesis, removal).forEach { store.sawEpoch(it, it.id, clock.instant()) }
        head = removal.id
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
