// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.MutableClock
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.user.Fingerprint
import `in`.onpy.lightview.engine.user.Mark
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

    private val phone = SyncDevice("phone", drive, clock, key)
    private val tablet = SyncDevice("tablet", drive, clock, key)
    private val old = SyncDevice("old", drive, clock, key)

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
        tablet.user.mark(setOf(Fingerprint("a".repeat(64))), Mark.Favorite, on = true)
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
        tablet.user.mark(setOf(Fingerprint("a".repeat(64))), Mark.Favorite, on = true)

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
    fun `a file under the epochs' prefix named as neither an epoch nor a card doesn't make the keys due`() {
        oldRemoved()
        tablet.keys.run()
        tablet.choices()

        drive.create(Epoch.PREFIX + "notes", "not an epoch".toByteArray(), emptyMap())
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
}
