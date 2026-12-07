// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.backup.BackupKey
import `in`.onpy.lightview.engine.backup.Passphrase
import `in`.onpy.lightview.engine.testUser
import `in`.onpy.lightview.engine.user.UserData
import java.security.MessageDigest
import java.time.Clock
import java.util.Random

/** Stands in for scrypt, which is too slow for tests. */
fun fakeDerive(passphrase: Passphrase, salt: ByteArray): BackupKey =
    BackupKey(
        MessageDigest.getInstance("SHA-256").digest(passphrase.text.toByteArray() + salt),
        salt.copyOf(),
        BackupKey.LOG_N,
    )

fun recoveryKey(): NewPassphrase =
    Passphrase.random().let { NewPassphrase(fakeDerive(it, ByteArray(16).also(Random()::nextBytes)), it) }

class TestSyncDevice(name: String, private val drive: AppData, private val clock: Clock, var recovery: NewPassphrase) {
    val db = testUser()
    val user = UserData(db, TestCatalog().db, clock).also { it.syncMirror() }
    val store = SyncStore(db)
    val info = DeviceInfo(name, name, "test")
    var membership: Membership? = null
    val asked = mutableListOf<KeyIntent>()

    /** Only a key whose passphrase the user was shown starts a library. */
    var passphraseKnown = true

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
                this@TestSyncDevice.membership = membership
            }

            override fun passphraseKey() = recovery.key

            override fun passphrase() = recovery.passphrase

            override fun passphraseKnown() = passphraseKnown

            override fun adopt(recovery: NewPassphrase) {
                this@TestSyncDevice.recovery = recovery
            }
        }

    val keys = Keys(drive, store, { info }, clock, local, intents, ::fakeDerive)

    fun turnOn(): Keys.Report {
        asked += KeyIntent.TurnOn(asked.size + 1L, null)
        return keys.run()
    }

    fun choices(): ChoiceSync.Report {
        val m = membership!!
        return ChoiceSync(drive, m.key, user, store, info, clock, m.signer, keys.roster(m), m.head).run()
    }

    fun sync(): SyncProblem? = keys.run().problem.also { if (it == null) choices() }
}
