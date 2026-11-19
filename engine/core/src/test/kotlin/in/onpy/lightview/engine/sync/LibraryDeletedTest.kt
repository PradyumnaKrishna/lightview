// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.MutableClock
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.backup.BackupKey
import `in`.onpy.lightview.engine.backup.Passphrase
import `in`.onpy.lightview.engine.testUser
import `in`.onpy.lightview.engine.user.Fingerprint
import `in`.onpy.lightview.engine.user.Mark
import `in`.onpy.lightview.engine.user.UserData
import org.json.JSONObject
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LibraryDeletedTest {
    private val drive = FakeAppData()
    private val clock = MutableClock()

    private inner class Device(name: String, var recovery: NewPassphrase) {
        val db = testUser()
        val user = UserData(db, TestCatalog().db, clock).also { it.syncMirror() }
        val store = SyncStore(db)
        val info = DeviceInfo(name, name, "test")
        var membership: Membership? = null
        val asked = mutableListOf<KeyIntent>()

        val intents =
            object : KeyIntents {
                override fun pending() = asked.toList()

                override fun satisfied(id: Long) {
                    asked.removeAll { it.id == id }
                }

                override fun failed(id: Long, problem: SyncProblem) = Unit
            }
        val local =
            object : LocalKeys {
                override fun membership() = membership

                override fun keep(membership: Membership) {
                    this@Device.membership = membership
                }

                override fun passphraseKey() = recovery.key

                override fun passphrase() = recovery.passphrase

                override fun passphraseKnown() = true

                override fun adopt(recovery: NewPassphrase) {
                    this@Device.recovery = recovery
                }
            }

        val keys = Keys(drive, user, store, { info }, clock, local, intents, ::derive)

        fun turnOn(): Keys.Report {
            asked += KeyIntent.TurnOn(asked.size + 1L, null)
            return keys.run()
        }

        fun choices(): ChoiceSync.Report {
            val m = membership!!
            return ChoiceSync(drive, m.key, user, store, info, clock, m.signer, keys.roster(m), m.head).run()
        }

        /** One sync: the Keys stage, then choices unless the Keys stage found a problem. */
        fun sync(): SyncProblem? = keys.run().problem.also { if (it == null) choices() }
    }

    private val key = recoveryKey()
    private val phone = Device("phone", key)
    private val tablet = Device("tablet", key)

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
        tablet.user.mark(setOf(Fingerprint("a".repeat(64))), Mark.Favorite, on = true)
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
    fun `a library gone from Drive is put back by no device while another library's keyring is there`() {
        deleteAll(library(), marked = false)
        drive.create(Keyring.FILE, Keyring.wrap(DataKey.random(), key.key).encode().toByteArray())

        val problem = tablet.keys.run().problem

        assertEquals(SyncProblem.LibraryDeleted(device = null), problem)
        assertEquals(listOf(Keyring.FILE), drive.names)
    }

    @Test
    fun `a library gone before epochs is reported, not thrown`() {
        phone.turnOn()
        deleteAll(phone.membership!!.key.libraryId, marked = false)

        assertEquals(SyncProblem.LibraryDeleted(device = null), phone.keys.run().problem)
    }

    @Test
    fun `a new library starts over one marked deleted, whose epochs an older build put back`() {
        val old = library()
        val head = drive.list(Epoch.PREFIX).first { Epoch.isEpoch(it.name) }
        val bytes = drive.read(head.id, Epoch.MOST)!!
        deleteAll(old, marked = true)
        // An older build, which doesn't read the mark, puts its head back.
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

    /** Drive's data deleted from [device] as the user's tap asks: sync off there, then the Keys stage's intent. */
    private fun askDeleteAll(device: Device, id: Long = 100): KeyIntent.DeleteAll {
        val library = device.membership?.key?.libraryId
        device.membership = null
        return KeyIntent.DeleteAll(id, library).also { device.asked += it }
    }

    private fun isKey(name: String) = name == Keyring.FILE || name.startsWith(Epoch.PREFIX)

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
        val keys = Keys(watched, phone.user, phone.store, { phone.info }, clock, phone.local, phone.intents, ::derive)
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
            tablet.user.mark(setOf(Fingerprint("%064x".format(favorite++))), Mark.Favorite, on = true)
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
    fun `deleting is held back by a device seen in 30 days whose entry doesn't say it reads the mark`() {
        val store = SyncStore(testUser())
        val entry = DeviceEntry("tablet", DeviceInfo("tablet", "", ""), clock.instant(), 0, 0)
        // As a build before marks wrote it: no `marks` field.
        val old = JSONObject(String(entry.encode())).apply { remove("marks") }
        val decoded = DeviceEntry.decode(Logical(FileKind.Device, "tablet"), old.toString().toByteArray())
        store.sawEntry("f1", assertIs<DeviceEntry.Decoded.Valid>(decoded).entry)
        assertEquals("tablet", Deletion.holdingBack(store, own = "phone", clock.instant())?.name)

        store.sawEntry("f1", entry.copy(seq = 1))
        assertNull(Deletion.holdingBack(store, own = "phone", clock.instant()))
    }

    @Test
    fun `a head epoch deleted while the library is still there is put back`() {
        library()
        val head = tablet.membership!!.head!!
        drive.list(Epoch.PREFIX).filter { it.name == Epoch.PREFIX + head }.forEach { drive.delete(it.id) }

        assertIs<SyncProblem.Rollback>(tablet.keys.run().problem)
        assertEquals(listOf(Epoch.PREFIX + head), drive.names.filter { Epoch.isEpoch(it) })
    }

    private companion object {
        fun recoveryKey(): NewPassphrase =
            Passphrase.random().let { NewPassphrase(derive(it, ByteArray(16).also(java.util.Random()::nextBytes)), it) }

        fun derive(passphrase: Passphrase, salt: ByteArray): BackupKey =
            BackupKey(
                MessageDigest.getInstance("SHA-256").digest(passphrase.text.toByteArray() + salt),
                salt.copyOf(),
                BackupKey.LOG_N,
            )
    }
}
