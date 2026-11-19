// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.MutableClock
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.backup.BackupKey
import `in`.onpy.lightview.engine.backup.Passphrase
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.testUser
import `in`.onpy.lightview.engine.user.Fingerprint
import `in`.onpy.lightview.engine.user.Mark
import `in`.onpy.lightview.engine.user.UserData
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class KeysChangedTest {
    private val drive = FakeAppData()
    private val clock = MutableClock()
    private val key = recoveryKey()

    private inner class Device(name: String) {
        val db = testUser()
        val user = UserData(db, TestCatalog().db, clock).also { it.syncMirror() }
        val store = SyncStore(db)
        val info = DeviceInfo(name, name, "test")
        var membership: Membership? = null
        var recovery = key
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

        fun choices(): ChoiceSync.Report {
            val m = membership!!
            return ChoiceSync(drive, m.key, user, store, info, clock, m.signer, keys.roster(m), m.head).run()
        }

        fun favorite() = user.mark(setOf(Fingerprint("a".repeat(64))), Mark.Favorite, on = true)
    }

    private val phone = Device("phone")
    private val tablet = Device("tablet")
    private val old = Device("old")

    private fun oldRemoved() {
        val all = listOf(phone, tablet, old)
        all.forEach { d ->
            d.asked += KeyIntent.TurnOn(1, null)
            d.keys.run()
        }
        repeat(3) { all.forEach { it.keys.run().also { _ -> it.choices() } } }
        phone.asked += KeyIntent.Remove(2, old.user.syncState().stream, recoveryKey(), phone.user.clockNow())
        phone.keys.run()
    }

    @Test
    fun `choices meeting a new epoch publish nothing until the Keys stage took it`() {
        oldRemoved()
        tablet.favorite()
        val before = drive.names

        tablet.choices()

        assertEquals(before, drive.names)
        assertTrue(tablet.store.keysDue)

        tablet.keys.run()
        tablet.choices()

        val batch =
            drive.list().filterNot { it.name in before }.single {
                tablet.membership!!.key.kindOf(it) ==
                    FileKind.Ops
            }
        val bytes = drive.read(batch.id, Long.MAX_VALUE)!!
        assertIs<DataKey.Opened.Open>(tablet.membership!!.key.open(batch.name, bytes))
        assertIs<DataKey.Opened.OtherKey>(old.membership!!.key.open(batch.name, bytes))
    }

    @Test
    fun `choices go on without the Keys stage when the keys didn't change since it ran`() {
        oldRemoved()
        tablet.keys.run()
        tablet.favorite()

        val report = tablet.choices()

        assertEquals(1, report.published)
        assertFalse(tablet.store.keysDue)
    }

    @Test
    fun `a removed device stops once its Keys stage ran, and isn't asked for it again`() {
        oldRemoved()
        old.choices()

        assertEquals(SyncProblem.KeyChanged, old.keys.run().problem)
        assertFalse(old.store.keysDue)
    }

    @Test
    fun `a key file the Keys stage refused doesn't make it due again when it shows up in the changes again`() {
        oldRemoved()
        tablet.keys.run()
        tablet.choices()
        val forged = drive.create(Epoch.PREFIX + "f".repeat(64), "not an epoch".toByteArray(), emptyMap())
        tablet.choices()
        tablet.keys.run()

        drive.update(forged, "still not an epoch".toByteArray(), emptyMap())
        tablet.choices()

        assertFalse(tablet.store.keysDue)
    }

    @Test
    fun `a change to the keys stays due when the Keys stage can't reach Drive`() {
        oldRemoved()
        tablet.choices()
        val offline =
            object : AppData by drive {
                override fun list(prefix: String): List<AppDataFile> =
                    throw SourceException(SourceError.Offline, "offline")
            }
        val keys = Keys(offline, tablet.user, tablet.store, { tablet.info }, clock, tablet.local, tablet.intents)

        assertFailsWith<SourceException> { keys.run() }

        assertTrue(tablet.store.keysDue)
    }

    @Test
    fun `a change to the keys stays due when the Keys stage found the keyring damaged`() {
        phone.asked += KeyIntent.TurnOn(1, null)
        phone.keys.run()
        drive.update(drive.list(Keyring.FILE).single().id, "damaged".toByteArray(), emptyMap())
        phone.store.keysDue = true

        assertEquals(SyncProblem.Damaged(1), phone.keys.run().problem)

        assertTrue(phone.store.keysDue)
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
