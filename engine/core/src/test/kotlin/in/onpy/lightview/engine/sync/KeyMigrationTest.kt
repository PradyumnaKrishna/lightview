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
        val intents =
            object : KeyIntents {
                override fun pending() = emptyList<KeyIntent>()

                override fun satisfied(id: Long) = Unit

                override fun failed(id: Long, problem: SyncProblem) = Unit
            }
        val local =
            object : LocalKeys {
                override fun membership() = membership

                override fun keep(membership: Membership) {
                    this@Device.membership = membership
                }

                override fun passphraseKey() = key

                override fun passphrase() = passphrase

                override fun passphraseKnown() = true

                override fun adopt(recovery: NewPassphrase) = Unit
            }

        init {
            val joined = joinLibrary(drive, key, null, startWith = null) as Joined.Ready
            membership = Membership(joined.key, keyringFile = joined.keyring.id, salt = key.salt)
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
        drive.create(Keyring.FILE, Keyring.wrap(DataKey.random(), key, version = 1).encode().toByteArray())
        val phone = Device("phone")
        val tablet = Device("tablet")
        tablet.sync(older = true)
        repeat(2) { phone.sync() }
        assertEquals(0, drive.list(Epoch.PREFIX).count { Epoch.isEpoch(it.name) })

        tablet.user.mark(setOf(favorite), Mark.Favorite, on = true)
        repeat(3) { listOf(phone, tablet).forEach { it.sync() } }

        assertEquals(
            1,
            drive
                .list(Epoch.PREFIX)
                .filter { Epoch.isEpoch(it.name) }
                .map { it.name }
                .toSet()
                .size,
        )
        assertEquals(phone.membership!!.head, tablet.membership!!.head)
        // Two devices moving at once make the same file.
        val keys = phone.membership!!.key
        assertEquals(Epoch.genesis(keys, key).name, Epoch.genesis(keys, key).name)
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
