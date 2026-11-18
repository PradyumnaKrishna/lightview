// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.MutableClock
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.backup.BackupKey
import `in`.onpy.lightview.engine.backup.Passphrase
import `in`.onpy.lightview.engine.testUser
import `in`.onpy.lightview.engine.user.ClockTime
import `in`.onpy.lightview.engine.user.Fingerprint
import `in`.onpy.lightview.engine.user.Mark
import `in`.onpy.lightview.engine.user.UserData
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A library on keyring version 1 moves to key epochs only
 * once every device in use reads them, and then every device makes the same genesis.
 */
class KeyMigrationTest {
    private val drive = FakeAppData()
    private val clock = MutableClock()
    private val passphrase = Passphrase.random()
    private val key = derive(passphrase, ByteArray(16) { it.toByte() })
    private val favorite = Fingerprint("a".repeat(64))

    private inner class Device(name: String) {
        val db = testUser()
        val user = UserData(db, TestCatalog().db, clock).also { it.syncMirror() }
        val store = SyncStore(db)
        val info = DeviceInfo(name, name, "test")
        var membership: Membership? = null
        var recovery = NewPassphrase(key, passphrase)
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

        init {
            val joined = joinLibrary(drive, key, null, startWith = null) as Joined.Ready
            membership = Membership(joined.key, keyringFile = joined.keyring.id, salt = key.salt, keyringKey = key)
        }

        private val keys get() = Keys(drive, user, store, { info }, clock, local, intents, ::derive)

        fun sync(older: Boolean = false) {
            keys.run()
            val m = membership!!
            ChoiceSync(drive, m.key, user, store, info, clock, m.signer, keys.roster(m), m.head).run()
            if (older) {
                DeviceEntries(drive, m.key, user, store, info, clock).write(force = true) { it.copy(keyring = 1) }
            }
        }
    }

    @Test
    fun `a version 1 library moves to one genesis once every device reads epochs`() {
        val keyring = Keyring.wrap(DataKey.random(), key, version = 1)
        drive.create(Keyring.FILE, keyring.encode().toByteArray())
        val phone = Device("phone")
        val tablet = Device("tablet")
        tablet.sync(older = true)
        repeat(2) { phone.sync() }
        assertEquals(0, drive.list(Epoch.PREFIX).count { Epoch.isEpoch(it.name) })
        // The user changes the recovery key on the phone while the library moves.
        val changed = Passphrase.random().let { NewPassphrase(derive(it, ByteArray(16) { 1 }), it) }
        phone.recovery = changed
        phone.asked += KeyIntent.ChangeKey(1, changed, ClockTime(clock.millis(), 0))

        tablet.user.mark(setOf(favorite), Mark.Favorite, on = true)
        repeat(3) { listOf(phone, tablet).forEach { it.sync() } }

        // Each device makes the genesis from the keyring as it is in Drive, so both make the
        // same one; the new key comes in the first epoch on it, which both take.
        val genesis = Epoch.genesis(keyring.unwrap(key)!!, key)
        val epochs = drive.list(Epoch.PREFIX).filter { Epoch.isEpoch(it.name) }
        assertEquals(
            listOf(genesis.name),
            epochs
                .filter {
                    drive.read(it.id, Epoch.MOST)!!.let { b ->
                        Epoch.parse(it.name, b)!!.parent ==
                            null
                    }
                }.map { it.name },
        )
        assertEquals(phone.membership!!.head, tablet.membership!!.head)
        assertTrue(tablet.recovery.key.sameAs(changed.key))
        assertEquals(setOf(favorite), phone.user.marked(setOf(favorite), Mark.Favorite))
    }

    private companion object {
        fun derive(passphrase: Passphrase, salt: ByteArray): BackupKey =
            BackupKey(
                MessageDigest.getInstance("SHA-256").digest(passphrase.text.toByteArray() + salt),
                salt,
                BackupKey.LOG_N,
            )
    }
}
