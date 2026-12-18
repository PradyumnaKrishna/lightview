// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup.sync

import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.backup.keys.BackupKey
import `in`.onpy.lightview.engine.backup.keys.NewPassphrase
import `in`.onpy.lightview.engine.backup.keys.Passphrase
import `in`.onpy.lightview.engine.backup.sync.epochs.Keys
import `in`.onpy.lightview.engine.backup.sync.epochs.LocalKeys
import `in`.onpy.lightview.engine.backup.sync.format.DeviceInfo
import `in`.onpy.lightview.engine.backup.sync.space.AppData
import `in`.onpy.lightview.engine.backup.sync.state.KeyIntent
import `in`.onpy.lightview.engine.backup.sync.state.KeyIntents
import `in`.onpy.lightview.engine.backup.sync.state.Membership
import `in`.onpy.lightview.engine.backup.sync.state.SyncStore
import `in`.onpy.lightview.engine.data.choices.testChoices
import `in`.onpy.lightview.engine.testUser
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

/** [NewPassphrase.toJson] for a test outside the core, where it is internal so that no key becomes bytes there. */
fun giftJson(kept: ByteArray, passphrase: String): String =
    NewPassphrase(BackupKey.decode(kept), Passphrase.parse(passphrase)).toJson().toString()

class TestSyncDevice(name: String, private val drive: AppData, private val clock: Clock, var recovery: NewPassphrase) {
    val db = testUser()
    val user = testChoices(db, TestCatalog().db, clock).also { it.syncMirror() }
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
