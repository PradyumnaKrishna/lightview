// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup.sync

import `in`.onpy.lightview.engine.MutableClock
import `in`.onpy.lightview.engine.backup.sync.crypto.Epoch
import `in`.onpy.lightview.engine.backup.sync.epochs.Keys
import `in`.onpy.lightview.engine.backup.sync.format.read
import `in`.onpy.lightview.engine.backup.sync.space.AppData
import `in`.onpy.lightview.engine.backup.sync.space.FakeAppData
import `in`.onpy.lightview.engine.backup.sync.state.KeyIntent
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * A device that crashed right after uploading the epoch removing another device, before
 * reading it back, still finishes the removal when the removed device turns against the
 * library.
 */
class RemovalCrashTest {
    private class Crash : RuntimeException()

    private val drive = FakeAppData()
    private val clock = MutableClock()
    private val key = recoveryKey()
    private val phone = TestSyncDevice("phone", drive, clock, key)
    private val old = TestSyncDevice("old", drive, clock, key)

    @BeforeTest
    fun bothNamed() {
        listOf(phone, old).forEach { it.turnOn() }
        repeat(3) { listOf(phone, old).forEach { it.keys.run() } }
    }

    /** The epoch removing [old], uploaded by [phone] as it crashed. */
    private fun removalCrashed(): Epoch {
        phone.asked += KeyIntent.Remove(9, old.store.stream(), recoveryKey(), phone.user.log.clockNow())
        val crashing =
            object : AppData by drive {
                override fun create(
                    name: String,
                    bytes: ByteArray,
                    properties: Map<String, String>,
                    sent: (bytes: Long) -> Unit,
                ) = drive.create(name, bytes, properties, sent).also { if (Epoch.isEpoch(name)) throw Crash() }
            }
        assertFailsWith<Crash> {
            Keys(crashing, phone.store, { phone.info }, clock, phone.local, phone.intents, ::fakeDerive).run()
        }
        return epoch { old.store.stream() in it.removed }
    }

    private fun epoch(which: (Epoch) -> Boolean) =
        drive
            .list(Epoch.PREFIX)
            .filter { Epoch.isEpoch(it.name) }
            .map { Epoch.parse(it.name, drive.read(it.id, Epoch.MOST)!!)!! }
            .single(which)

    @Test
    fun `the removed device deleting the epoch the removal builds on doesn't undo it`() {
        val removal = removalCrashed()
        drive.list(Epoch.PREFIX).filter { it.name == Epoch.PREFIX + removal.parent }.forEach { drive.delete(it.id) }

        phone.keys.run()

        assertEquals(removal.id, phone.membership!!.head)
    }

    @Test
    fun `the user's recovery key settling a fork the removed device made takes the removal`() {
        // Past the genesis, where cards may author; then a key of its own for the epoch past
        // the fork, so the key the user gives chooses its branch.
        phone.asked += KeyIntent.ChangeKey(7, recoveryKey(), phone.user.log.clockNow())
        phone.keys.run()
        old.keys.run()
        val forked = epoch { it.id == phone.membership!!.head }
        val shown = recoveryKey()
        phone.asked += KeyIntent.ChangeKey(8, shown, phone.user.log.clockNow())
        phone.keys.run()
        val removal = removalCrashed()
        val o = old.membership!!
        val hostile =
            Epoch.make(
                forked,
                old.store.stream(),
                o.device!!,
                o.key.current(forked.keyId).rotated(),
                recoveryKey(),
                null,
                setOf(phone.store.stream()),
                forked.members,
            )
        drive.create(hostile.name, hostile.bytes)

        phone.asked += KeyIntent.TurnOn(10, shown.passphrase)
        phone.keys.run()

        assertEquals(removal.id, phone.membership!!.head)
    }
}
