// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup.sync

import `in`.onpy.lightview.engine.MutableClock
import `in`.onpy.lightview.engine.backup.sync.crypto.Epoch
import `in`.onpy.lightview.engine.backup.sync.crypto.TurnOnRefusal
import `in`.onpy.lightview.engine.backup.sync.space.AppData
import `in`.onpy.lightview.engine.backup.sync.space.FakeAppData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class KeysStartTest {
    private val drive = FakeAppData()
    private val clock = MutableClock()
    private val phone = TestSyncDevice("phone", drive, clock, recoveryKey())

    @Test
    fun `a library is never started with a key whose passphrase the user wasn't shown`() {
        phone.passphraseKnown = false

        assertEquals(Unlock.State.NeedsKey(libraryExists = false, wrong = false), phone.turnOn().turnOn)
        assertTrue(drive.names.isEmpty(), "nothing was written")
    }

    @Test
    fun `only a device never part of the library joins it as new, not its starter coming back`() {
        phone.turnOn()
        val tablet = TestSyncDevice("tablet", drive, clock, phone.recovery)
        phone.membership = null

        assertEquals(Unlock.State.On(created = false, firstJoin = false), phone.turnOn().turnOn)
        assertEquals(Unlock.State.On(created = false, firstJoin = true), tablet.turnOn().turnOn)
    }

    @Test
    fun `no library is started beside one a newer app made`() {
        val made = TestSyncDevice("tablet", FakeAppData(), clock, recoveryKey()).also { it.turnOn() }
        val genesis =
            made.store
                .epochs()
                .values
                .single()
        val body = org.json.JSONObject(String(genesis.bytes)).getString("body")
        val newer = """{"body":${org.json.JSONObject.quote(body.replace("\"readVersion\":2", "\"readVersion\":3"))}}"""
        drive.create(Epoch.PREFIX + Epoch.sha256(newer.toByteArray()), newer.toByteArray())

        assertEquals(Unlock.State.Refused(TurnOnRefusal.NewerApp), phone.turnOn().turnOn)
        assertEquals(1, drive.names.size)
    }

    @Test
    fun `a library an earlier app made is passed over, and a new one starts beside it`() {
        val made = TestSyncDevice("tablet", FakeAppData(), clock, recoveryKey()).also { it.turnOn() }
        val body =
            org.json
                .JSONObject(
                    String(
                        made.store
                            .epochs()
                            .values
                            .single()
                            .bytes,
                    ),
                ).getString("body")
        val earlier =
            """{"body":${org.json.JSONObject.quote(
                body.replace("\"version\":2,\"readVersion\":2", "\"version\":1,\"readVersion\":1"),
            )}}"""
        drive.create(Epoch.PREFIX + Epoch.sha256(earlier.toByteArray()), earlier.toByteArray())

        assertIs<Unlock.State.On>(phone.turnOn().turnOn)
    }

    @Test
    fun `two devices that started a library at once end on the same one`() {
        // The tablet starts while it can't see the phone's genesis: each keeps its own.
        var hidden = emptySet<String>()
        val blind =
            object : AppData by drive {
                override fun list(prefix: String) = drive.list(prefix).filter { it.name !in hidden }
            }
        phone.turnOn()
        hidden = drive.names.toSet()
        val tablet = TestSyncDevice("tablet", blind, clock, phone.recovery)
        tablet.turnOn()
        hidden = emptySet()
        assertNotEquals(phone.membership!!.key.libraryId, tablet.membership!!.key.libraryId)

        listOf(phone, tablet).forEach { it.sync() }

        assertEquals(phone.membership!!.key.libraryId, tablet.membership!!.key.libraryId)
    }
}
