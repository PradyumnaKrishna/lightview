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
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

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

        assertEquals(SyncProblem.LibraryDeleted("phone", clock.instant()), problem)
        assertEquals(1, drive.list().size)
    }

    @Test
    fun `choices stop at the mark and publish nothing`() {
        val library = library()
        tablet.user.mark(setOf(Fingerprint("a".repeat(64))), Mark.Favorite, on = true)
        deleteAll(library, marked = true)

        val report = tablet.choices()

        assertEquals("phone", report.deleted?.device)
        assertEquals(1, drive.list().size)
    }

    @Test
    fun `a library gone from Drive without a mark is put back by no device`() {
        deleteAll(library(), marked = false)

        val problem = tablet.keys.run().problem

        assertEquals(SyncProblem.LibraryGone, problem)
        assertEquals(0, drive.list().size)
    }

    @Test
    fun `a library gone from Drive is put back by no device while another library's keyring is there`() {
        deleteAll(library(), marked = false)
        drive.create(Keyring.FILE, Keyring.wrap(DataKey.random(), key.key).encode().toByteArray())

        val problem = tablet.keys.run().problem

        assertEquals(SyncProblem.LibraryGone, problem)
        assertEquals(listOf(Keyring.FILE), drive.names)
    }

    @Test
    fun `a library gone before epochs is reported, not thrown`() {
        phone.turnOn()
        deleteAll(phone.membership!!.key.libraryId, marked = false)

        assertEquals(SyncProblem.LibraryGone, phone.keys.run().problem)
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
