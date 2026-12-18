// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup.sync

import `in`.onpy.lightview.engine.MutableClock
import `in`.onpy.lightview.engine.backup.sync.crypto.DataKey
import `in`.onpy.lightview.engine.backup.sync.crypto.Epoch
import `in`.onpy.lightview.engine.backup.sync.epochs.Keys
import `in`.onpy.lightview.engine.backup.sync.format.read
import `in`.onpy.lightview.engine.backup.sync.space.AppData
import `in`.onpy.lightview.engine.backup.sync.space.FakeAppData
import `in`.onpy.lightview.engine.backup.sync.state.KeyIntent
import `in`.onpy.lightview.engine.data.choices.Mark
import `in`.onpy.lightview.engine.data.identity.Fingerprint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LibraryDeletedTest {
    private val drive = FakeAppData()
    private val clock = MutableClock()

    private val key = recoveryKey()
    private val phone = TestSyncDevice("phone", drive, clock, key)
    private val tablet = TestSyncDevice("tablet", drive, clock, key)

    private fun library(): String {
        phone.turnOn()
        tablet.turnOn()
        repeat(3) { listOf(phone, tablet).forEach { it.sync() } }
        val m = tablet.membership!!
        assertNotEquals(null, m.head)
        return m.key.libraryId
    }

    private fun deleteAll(libraryId: String, marked: Boolean) {
        if (marked) Deletion.write(drive, libraryId, "phone", clock.instant())
        drive.list().filterNot { Deletion.libraryOf(it.name) != null }.forEach { drive.delete(it.id) }
    }

    @Test
    fun `a library marked deleted is put back by no device, and stops it`() {
        deleteAll(library(), marked = true)

        val problem = tablet.keys.run().problem

        assertEquals(SyncProblem.LibraryDeleted("phone"), problem)
        assertEquals(1, drive.list().size)
    }

    @Test
    fun `choices stop at the mark and publish nothing`() {
        val library = library()
        tablet.user.marks.mark(setOf(Fingerprint("a".repeat(64))), Mark.Favorite, on = true)
        deleteAll(library, marked = true)

        val report = tablet.choices()

        assertEquals(SyncProblem.LibraryDeleted("phone"), report.stop)
        assertEquals(1, drive.list().size)
    }

    @Test
    fun `a library gone from Drive without a mark is put back by no device`() {
        deleteAll(library(), marked = false)

        val problem = tablet.keys.run().problem

        assertEquals(SyncProblem.LibraryDeleted(device = null), problem)
        assertEquals(0, drive.list().size)
    }

    @Test
    fun `a library gone from Drive is put back by no device while another library's epoch is there`() {
        deleteAll(library(), marked = false)
        val other = Epoch.genesis(DataKey.random(), key.key)
        drive.create(other.name, other.bytes)

        val problem = tablet.keys.run().problem

        assertEquals(SyncProblem.LibraryDeleted(device = null), problem)
        assertEquals(listOf(other.name), drive.names)
    }

    @Test
    fun `a library gone right after it started is reported, not thrown`() {
        phone.turnOn()
        deleteAll(phone.membership!!.key.libraryId, marked = false)

        assertEquals(SyncProblem.LibraryDeleted(device = null), phone.keys.run().problem)
    }

    @Test
    fun `a new library starts over one marked deleted, whose epochs were put back`() {
        val old = library()
        val head = drive.list(Epoch.PREFIX).first { Epoch.isEpoch(it.name) }
        val bytes = drive.read(head.id, Epoch.MOST)!!
        deleteAll(old, marked = true)
        // A device that hadn't met the mark yet puts its head back.
        drive.create(head.name, bytes)
        assertIs<SyncProblem.LibraryDeleted>(tablet.sync())

        phone.membership = null
        phone.recovery = recoveryKey()
        val on = phone.turnOn()

        assertEquals(Unlock.State.On(created = true), on.turnOn)
        assertNotEquals(old, phone.membership!!.key.libraryId)
        repeat(3) {
            assertNull(phone.sync())
            tablet.sync()
        }
    }

    private fun askDeleteAll(device: TestSyncDevice, id: Long = 100): KeyIntent.DeleteAll {
        val library = device.membership?.key?.libraryId
        device.membership = null
        return KeyIntent.DeleteAll(id, library).also { device.asked += it }
    }

    private fun isKey(name: String) = name.startsWith(Epoch.PREFIX)

    @Test
    fun `a deletion stopped part-way goes on, deletes the keys last and leaves only the mark`() {
        val old = library()
        val deleted = java.util.Collections.synchronizedList(mutableListOf<String>())
        val watched =
            object : AppData by drive {
                override fun delete(id: String) {
                    deleted += drive.file(id)!!.name
                    drive.delete(id)
                }
            }
        val keys =
            Keys(watched, phone.store, { phone.info }, clock, phone.local, phone.intents, ::fakeDerive)
        askDeleteAll(phone)
        var asked = 0

        val stopped = keys.run(keepGoing = { asked++ < 1 })
        val done = keys.run()

        assertTrue(stopped.deleting!! > 0)
        assertNull(done.deleting)
        assertEquals(listOf(Deletion.PREFIX + old), drive.names)
        assertTrue(deleted.indexOfFirst(::isKey) > deleted.indexOfLast { !isKey(it) })
        assertTrue(phone.asked.isEmpty())
    }

    @Test
    fun `a device writing during a deletion stops at the mark, and nothing of the library is left`() {
        val old = library()
        askDeleteAll(phone)
        var favorite = 0
        var problem: SyncProblem? = null

        phone.keys.run(keepGoing = {
            // The tablet goes on between deletes: an upload under way since before the mark
            // lands after the listing, and its next sync comes.
            if (favorite == 0) drive.create("in-flight", ByteArray(1))
            tablet.user.marks.mark(setOf(Fingerprint("%064x".format(favorite++))), Mark.Favorite, on = true)
            tablet.choices()
            problem = tablet.keys.run().problem
            true
        })

        assertIs<SyncProblem.LibraryDeleted>(problem)
        assertEquals(listOf(Deletion.PREFIX + old), drive.names)
        assertIs<SyncProblem.LibraryDeleted>(tablet.sync())
        assertEquals(listOf(Deletion.PREFIX + old), drive.names)
    }

    @Test
    fun `turning on with a new key after a deletion starts a new library`() {
        val old = library()
        askDeleteAll(phone)
        phone.recovery = recoveryKey()

        val on = phone.turnOn()

        assertEquals(Unlock.State.On(created = true), on.turnOn)
        assertNotEquals(old, phone.membership!!.key.libraryId)
        assertNull(phone.sync())
    }

    @Test
    fun `a head epoch deleted while the library is still there is put back`() {
        library()
        val changed = recoveryKey()
        phone.recovery = changed
        phone.asked += KeyIntent.ChangeKey(1, changed, phone.user.log.clockNow())
        repeat(2) { listOf(phone, tablet).forEach { it.sync() } }
        val head = tablet.membership!!.head!!
        assertNotEquals(tablet.membership!!.genesis, head)
        drive.list(Epoch.PREFIX).filter { it.name == Epoch.PREFIX + head }.forEach { drive.delete(it.id) }

        assertIs<SyncProblem.Rollback>(tablet.keys.run().problem)
        assertTrue(Epoch.PREFIX + head in drive.names)
    }
}
