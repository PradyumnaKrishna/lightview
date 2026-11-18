// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.MutableClock
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.backup.BackupKey
import `in`.onpy.lightview.engine.backup.Passphrase
import `in`.onpy.lightview.engine.testUser
import `in`.onpy.lightview.engine.user.ClockTime
import `in`.onpy.lightview.engine.user.UserData
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class KeyReplacedTest {
    private val drive = FakeAppData()
    private val clock = MutableClock()
    private val passphrase = Passphrase.random()
    private val key = derive(passphrase, ByteArray(16) { it.toByte() })

    private inner class Device(name: String) {
        val db = testUser()
        val user = UserData(db, TestCatalog().db, clock).also { it.syncMirror() }
        val store = SyncStore(db)
        val info = DeviceInfo(name, name, "test")
        var membership: Membership? = null
        var recovery = NewPassphrase(key, passphrase)
        val asked = mutableListOf<KeyIntent>()

        /** Whether any run so far reported the recovery key replaced. */
        var replaced = false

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

        fun sync() {
            replaced = keys.run().keyReplaced || replaced
            val m = membership!!
            ChoiceSync(drive, m.key, user, store, info, clock, m.signer, keys.roster(m), m.head).run()
        }
    }

    @Test
    fun `a newer recovery key asked on another device is reported where it replaces the kept one`() {
        drive.create(Keyring.FILE, Keyring.wrap(DataKey.random(), key).encode().toByteArray())
        val phone = Device("phone")
        val tablet = Device("tablet")
        repeat(3) { listOf(phone, tablet).forEach { it.sync() } }

        val changed = Passphrase.random().let { NewPassphrase(derive(it, ByteArray(16) { 1 }), it) }
        phone.recovery = changed
        phone.asked += KeyIntent.ChangeKey(1, changed, ClockTime(clock.millis(), 0))
        repeat(2) { listOf(phone, tablet).forEach { it.sync() } }

        assertTrue(tablet.recovery.key.sameAs(changed.key))
        assertTrue(tablet.replaced)
        assertFalse(phone.replaced)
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
