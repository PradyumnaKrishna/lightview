// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup.sync

import `in`.onpy.lightview.engine.MutableClock
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.backup.sync.crypto.DataKey
import `in`.onpy.lightview.engine.backup.sync.format.DeviceInfo
import `in`.onpy.lightview.engine.backup.sync.format.FileKind
import `in`.onpy.lightview.engine.backup.sync.format.read
import `in`.onpy.lightview.engine.backup.sync.space.AppData
import `in`.onpy.lightview.engine.backup.sync.space.AppDataChanges
import `in`.onpy.lightview.engine.backup.sync.space.AppDataFile
import `in`.onpy.lightview.engine.backup.sync.space.FakeAppData
import `in`.onpy.lightview.engine.backup.sync.state.SyncStore
import `in`.onpy.lightview.engine.data.choices.ChoiceLog
import `in`.onpy.lightview.engine.data.choices.Mark
import `in`.onpy.lightview.engine.data.choices.logOldAlbum
import `in`.onpy.lightview.engine.data.choices.testChoices
import `in`.onpy.lightview.engine.data.identity.DisplayName
import `in`.onpy.lightview.engine.data.identity.FaceBox
import `in`.onpy.lightview.engine.data.identity.FaceKey
import `in`.onpy.lightview.engine.data.identity.Fingerprint
import `in`.onpy.lightview.engine.smart.analysis.FakeFaces
import `in`.onpy.lightview.engine.smart.analysis.peopleProfile
import `in`.onpy.lightview.engine.smart.people.ChoiceCheck
import `in`.onpy.lightview.engine.smart.people.FaceGroups
import `in`.onpy.lightview.engine.smart.people.People
import `in`.onpy.lightview.engine.smart.people.checkChoices
import `in`.onpy.lightview.engine.smart.people.choiceFaces
import `in`.onpy.lightview.engine.smart.people.makeEveryChoice
import `in`.onpy.lightview.engine.testUser
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChoiceSyncTest {
    private val drive = FakeAppData()
    private val clock = MutableClock()
    private val key = DataKey.random()
    private val a = Fingerprint("a".repeat(64))

    private inner class Device(name: String, data: AppData = drive, clock: MutableClock = this.clock) {
        val db = testUser()
        val choices = testChoices(db, TestCatalog().db, clock).also { it.syncMirror() }
        val store = SyncStore(db)
        val sync = ChoiceSync(data, key, choices, store, DeviceInfo(name, name, "test"), clock)

        fun favorites() = choices.marks.marked(setOf(a), Mark.Favorite)
    }

    @Test
    fun `a choice made on one device reaches the other, and so does undoing it there`() {
        val phone = Device("phone")
        val tablet = Device("tablet")

        phone.choices.marks.mark(setOf(a), Mark.Favorite, on = true)
        phone.sync.run()
        tablet.sync.run()
        assertEquals(setOf(a), tablet.favorites())

        clock.advance(Duration.ofMinutes(1))
        tablet.choices.marks.mark(setOf(a), Mark.Favorite, on = false)
        tablet.sync.run()
        phone.sync.run()
        assertEquals(emptySet(), phone.favorites())
    }

    @Test
    fun `album operations from a device on an older build are ignored, its other choices kept`() {
        val old = Device("old")
        val phone = Device("phone")
        old.choices.marks.mark(setOf(a), Mark.Favorite, on = true)
        old.db.logOldAlbum(a, clock.millis())

        old.sync.run()
        phone.sync.run()

        assertEquals(setOf(a), phone.favorites())
        val ops = phone.choices.log.ops()
        assertTrue(ops.none { it.field in ChoiceLog.RETIRED })
    }

    @Test
    fun `a person named on one device, and a merge done on the other, reach both`() {
        val phone = Device("phone")
        val tablet = Device("tablet")
        val face = { box: Int -> FaceKey(a, FaceBox(box, box, box + 100, box + 100)) }
        val asha = phone.choices.people.create(listOf(face(100)), DisplayName.parse("Asha"))
        val other = phone.choices.people.create(listOf(face(400)))
        phone.sync.run()
        tablet.sync.run()

        clock.advance(Duration.ofMinutes(1))
        tablet.choices.people.merge(asha, listOf(other))
        tablet.sync.run()
        phone.sync.run()

        val folded = phone.choices.people.folded()
        assertEquals(setOf(asha), folded.persons.keys)
        assertEquals("Asha", folded.persons.getValue(asha).name)
        assertEquals(asha, folded.resolve(other))
    }

    @Test
    fun `every choice about people reaches the other device, which places the faces found as chosen`() {
        val phone = Device("phone")
        val tablet = Device("tablet")
        val keys = choiceFaces()
        phone.choices.people.makeEveryChoice(keys)
        phone.sync.run()
        tablet.sync.run()

        val chosen = tablet.choices.people.folded()
        val fake = FakeFaces()
        val centre = fake.person()

        fun standard(found: Int): People.State {
            val faces =
                keys.take(found).mapIndexed { i, key ->
                    fake.face(i + 1L, centre)
                    People.Face(i + 1L, key, "c$i", FakeFaces.GOOD, peopleProfile)
                }
            return People.assign(
                faces,
                fake.lists(),
                fake.vectors(),
                chosen,
                FaceGroups.Grouping(emptyMap(), 1),
                peopleProfile,
            )
        }

        assertEquals(phone.choices.people.folded(), chosen)
        assertEquals(ChoiceCheck(found = 8), standard(found = 8).checkChoices())
        assertEquals(ChoiceCheck(found = 9), standard(found = 12).checkChoices())
    }

    @Test
    fun `choices received from another device are not published again`() {
        val phone = Device("phone")
        val tablet = Device("tablet")
        phone.choices.marks.mark(setOf(a), Mark.Favorite, on = true)
        phone.sync.run()

        val report = tablet.sync.run()

        assertEquals(1, report.merged)
        assertEquals(0, report.published)
    }

    @Test
    fun `a choice received through sync and held as dated ahead is not published once released`() {
        val phone = Device("phone", clock = MutableClock(clock.now.plus(Duration.ofDays(2))))
        val tablet = Device("tablet")
        phone.choices.marks.mark(setOf(a), Mark.Favorite, on = true)
        phone.sync.run()
        tablet.sync.run()
        assertEquals(emptySet(), tablet.favorites())

        clock.advance(Duration.ofDays(2))
        val report = tablet.sync.run()

        assertEquals(setOf(a), tablet.favorites())
        assertEquals(0, report.published)
    }

    @Test
    fun `joining another library forgets what this phone knew of the last one's Drive folder`() {
        val phone = Device("phone")
        val tablet = Device("Galaxy Tab")
        val devices = { phone.store.peers().map { it.name } }
        phone.store.joinedLibrary(key.libraryId)
        tablet.sync.run()
        phone.sync.run()

        phone.store.joinedLibrary(key.libraryId)
        assertTrue("Galaxy Tab" in devices())

        phone.store.joinedLibrary("library-2")
        assertEquals(emptyList(), devices())
    }

    @Test
    fun `a cancelled sync publishes nothing, and the next one brings in what it didn't read`() {
        val phone = Device("phone")
        val tablet = Device("tablet")
        phone.choices.marks.mark(setOf(a), Mark.Favorite, on = true)
        phone.sync.run()
        tablet.choices.marks.mark(setOf(Fingerprint("b".repeat(64))), Mark.Hidden, on = true)

        val cancelled = tablet.sync.run(keepGoing = { false })
        assertTrue(cancelled.stopped)
        assertEquals(0, cancelled.published)

        tablet.sync.run()
        assertEquals(setOf(a), tablet.favorites())
    }

    @Test
    fun `a pull longer than a slice finishes over several, reading each batch once`() {
        val phone = Device("phone")
        val tablet = Device("tablet")
        tablet.sync.run()
        val items = (0 until 250).map { Fingerprint("%064x".format(it)) }.toSet()
        items.forEach {
            phone.choices.marks.mark(setOf(it), Mark.Favorite, on = true)
            phone.sync.run()
        }

        var slices = 0
        do {
            val before = drive.reads.values.sum()
            val slice = tablet.sync.run(keepGoing = { drive.reads.values.sum() - before < 40 })
        } while (slice.stopped && ++slices < 20)

        assertEquals(items, tablet.choices.marks.marked(items, Mark.Favorite))
        val batches = drive.list().filter { key.kindOf(it) == FileKind.Ops }.map { it.id }
        assertEquals(batches.size, batches.sumOf { drive.reads[it] ?: 0 })
    }

    @Test
    fun `a first run says what it read, by kind`() {
        val phone = Device("phone")
        repeat(3) {
            phone.choices.marks.mark(setOf(Fingerprint("%064x".format(it))), Mark.Favorite, on = true)
            phone.sync.run()
        }

        val read = Device("tablet").sync.run().read

        assertEquals(3, read["batch"])
        assertEquals(1, read["entry"])
    }

    @Test
    fun `a file deleted between listing and reading counts as removed, not as a failure`() {
        val phone = Device("phone")
        phone.choices.marks.mark(setOf(a), Mark.Favorite, on = true)
        phone.sync.run()
        val batch = drive.list().single { key.kindOf(it) == FileKind.Ops }
        // Its writer deletes it (a copy covers it) right after this device listed it.
        val deletedAfterListing =
            object : AppData by drive {
                override fun list(prefix: String) =
                    drive.list(prefix).also { drive.file(batch.id)?.let { drive.delete(it.id) } }
            }

        val tablet = Device("tablet", deletedAfterListing)
        val report = tablet.sync.run()

        assertEquals(0, report.damaged)
        assertNull(tablet.store.fileNamed(batch.name))
        assertEquals(emptyList(), tablet.store.waiting(stamp = ""))
    }

    @Test
    fun `two installs writing the same batch before one starts afresh are both merged`() {
        val b = Fingerprint("b".repeat(64))
        // The copy listed nothing before it published: it hasn't seen the phone's entry yet.
        val blind =
            object : AppData by drive {
                override fun list(prefix: String) = emptyList<AppDataFile>()

                override fun changes(token: String) = AppDataChanges(emptyList(), emptyList(), token, more = false)
            }
        val phone = Device("phone").also { it.store.restartStream("copied") }
        val copy = Device("copy", blind).also { it.store.restartStream("copied") }
        val tablet = Device("tablet")
        phone.choices.marks.mark(setOf(a), Mark.Favorite, on = true)
        phone.sync.run()
        tablet.sync.run()

        copy.choices.marks.mark(setOf(b), Mark.Favorite, on = true)
        copy.sync.run()
        tablet.sync.run()

        assertEquals(setOf(a, b), tablet.choices.marks.marked(setOf(a, b), Mark.Favorite))
    }

    @Test
    fun `a file swapped for another is refused, not merged`() {
        val phone = Device("phone")
        phone.choices.marks.mark(setOf(a), Mark.Favorite, on = true)
        phone.sync.run()
        clock.advance(Duration.ofMinutes(1))
        phone.choices.marks.mark(setOf(a), Mark.Hidden, on = true)
        phone.sync.run()
        val batches = drive.list().filter { key.kindOf(it) == FileKind.Ops }.map { it.id }
        drive.swap(batches[0], batches[1])

        val report = Device("tablet").sync.run()

        assertEquals(2, report.damaged)
    }

    @Test
    fun `an entry gone back to an older state is reported as a rollback, naming the device`() {
        val phone = Device("Pixel 9a")
        val tablet = Device("Galaxy Tab")
        phone.sync.run()
        val entry = drive.list().single { key.kindOf(it) == FileKind.Device }
        val older = drive.read(entry.id, Long.MAX_VALUE)!!
        clock.advance(Duration.ofHours(7))
        phone.sync.run()
        tablet.sync.run()

        drive.update(entry.id, older)

        assertEquals("Pixel 9a", tablet.sync.run().rolledBack)
    }

    @Test
    fun `an older entry put back after its file was deleted is still a rollback`() {
        val phone = Device("Pixel 9a")
        val tablet = Device("Galaxy Tab")
        phone.sync.run()
        val entry = drive.list().single { key.kindOf(it) == FileKind.Device }
        val older = drive.read(entry.id, Long.MAX_VALUE)!!
        clock.advance(Duration.ofHours(7))
        phone.sync.run()
        tablet.sync.run()

        drive.delete(entry.id)
        tablet.sync.run()
        drive.create(entry.name, older, entry.properties)

        assertEquals("Pixel 9a", tablet.sync.run().rolledBack)
    }

    @Test
    fun `an entry under another device's name is refused`() {
        val phone = Device("Pixel 9a")
        val tablet = Device("Galaxy Tab")
        phone.sync.run()
        tablet.sync.run()
        val entries = drive.list().filter { key.kindOf(it) == FileKind.Device }.map { it.id }

        drive.swap(entries[0], entries[1])
        val laptop = Device("Laptop")
        val report = laptop.sync.run()

        assertEquals(2, report.damaged)
        assertEquals(listOf("Laptop"), laptop.store.peers().map { it.name })
    }

    @Test
    fun `a file planted larger than its kind holds is refused unread, and the sync goes on`() {
        val phone = Device("phone")
        val planted = (FileKind.Ops.most + 1).toInt()
        val name = key.nameOf("ops/planted/0")
        drive.create(name, ByteArray(planted), key.propertiesOf(FileKind.Ops, name))

        val report = phone.sync.run()

        assertEquals(1, report.damaged)
        assertTrue(drive.bytesRead < planted)
    }
}
