// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.MutableClock
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.backup.BackupKey
import `in`.onpy.lightview.engine.backup.Passphrase
import `in`.onpy.lightview.engine.testUser
import `in`.onpy.lightview.engine.user.AlbumName
import `in`.onpy.lightview.engine.user.Fingerprint
import `in`.onpy.lightview.engine.user.Mark
import `in`.onpy.lightview.engine.user.UserData
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ChoiceSyncTest {
    private val drive = FakeAppData()
    private val clock = MutableClock()
    private val passphrase = Passphrase.parse("123456789012345678901234567890")!!
    private val a = Fingerprint("a".repeat(64))

    /** One install of the library: its own choices, joined to [drive] with the passphrase. */
    private inner class Device(name: String) {
        val choices = UserData(testUser(), TestCatalog().db, clock).also { it.syncMirror() }
        val joined =
            assertIs<Joined.Ready>(
                joinLibrary(drive, kept = null, passphrase = passphrase, startWith = BackupKey.derive(passphrase)),
            )
        val sync = ChoiceSync(drive, joined.key, choices, name, clock)

        fun favorites() = choices.marked(setOf(a), Mark.Favorite)
    }

    @Test
    fun `a choice made on one device reaches the other, and so does undoing it there`() {
        val phone = Device("phone")
        val tablet = Device("tablet")

        phone.choices.mark(setOf(a), Mark.Favorite, on = true)
        phone.sync.run()
        tablet.sync.run()
        assertEquals(setOf(a), tablet.favorites())

        clock.advance(Duration.ofMinutes(1))
        tablet.choices.mark(setOf(a), Mark.Favorite, on = false)
        tablet.sync.run()
        phone.sync.run()
        assertEquals(emptySet(), phone.favorites())
    }

    @Test
    fun `choices received from another device are not published again`() {
        val phone = Device("phone")
        val tablet = Device("tablet")
        phone.choices.mark(setOf(a), Mark.Favorite, on = true)
        phone.sync.run()

        val report = tablet.sync.run()

        assertEquals(1, report.merged)
        assertEquals(0, report.published)
    }

    @Test
    fun `joining another library forgets what this phone knew of the last one's Drive folder`() {
        val choices = UserData(testUser(), TestCatalog().db, clock)
        // A state from before libraries were recorded is the library's it joins next.
        choices.startSyncStream("stream")
        choices.backedUp(listOf(a to false))
        choices.joinedLibrary("library-1")
        assertEquals(mapOf(a to false), choices.backedUp())

        choices.joinedLibrary("library-1")
        assertEquals(mapOf(a to false), choices.backedUp())

        choices.joinedLibrary("library-2")
        assertEquals(emptyMap(), choices.backedUp())
    }

    @Test
    fun `a cancelled sync publishes nothing, and the next one brings in what it didn't read`() {
        val phone = Device("phone")
        val tablet = Device("tablet")
        phone.choices.mark(setOf(a), Mark.Favorite, on = true)
        phone.sync.run()
        tablet.choices.createAlbum(AlbumName.parse("Goa")!!)

        val cancelled = tablet.sync.run(stopped = { true })
        assertTrue(cancelled.stopped)
        assertEquals(0, cancelled.published)

        tablet.sync.run()
        assertEquals(setOf(a), tablet.favorites())
    }

    @Test
    fun `after compaction a new device still gets every choice, from fewer files`() {
        val phone = Device("phone")
        val album = phone.choices.createAlbum(AlbumName.parse("Goa")!!)
        phone.sync.run()
        repeat(ChoiceSync.COMPACT_AFTER.toInt()) { i ->
            clock.advance(Duration.ofSeconds(1))
            phone.choices.mark(setOf(a), Mark.Favorite, on = i % 2 == 0)
            phone.sync.run()
        }

        val tablet = Device("tablet")
        tablet.sync.run()

        assertEquals(phone.choices.snapshot(), tablet.choices.snapshot())
        assertEquals(
            album,
            tablet.choices
                .snapshot()
                .albums
                .single()
                .id,
        )
        assertTrue(drive.names.size < 10, "${drive.names.size} files after compaction")
    }

    @Test
    fun `a file swapped for another is refused, not merged`() {
        val phone = Device("phone")
        phone.choices.mark(setOf(a), Mark.Favorite, on = true)
        phone.sync.run()
        clock.advance(Duration.ofMinutes(1))
        phone.choices.mark(setOf(a), Mark.Hidden, on = true)
        phone.sync.run()
        val batches = drive.list().filter { Regex("[0-9a-f]{64}").matches(it.name) }.map { it.id }
        drive.swap(batches[0], batches[1])

        val report = Device("tablet").sync.run()

        assertEquals(2, report.damaged)
    }

    @Test
    fun `a wrong passphrase opens nothing, and this phone's own key opens what it wrapped`() {
        val phone = Device("phone")

        val other = Passphrase.parse("1".repeat(30))!!
        assertIs<Joined.WrongPassphrase>(joinLibrary(drive, kept = null, passphrase = other, startWith = null))
        assertIs<Joined.Ready>(
            joinLibrary(drive, kept = phone.joined.passphraseKey, passphrase = null, startWith = null),
        )
    }

    @Test
    fun `a library is never started with a key whose passphrase the user wasn't shown`() {
        val oldKey = BackupKey.derive(Passphrase.random())

        assertEquals(
            Joined.NeedsPassphrase(libraryExists = false),
            joinLibrary(drive, kept = oldKey, passphrase = null, startWith = null),
        )
        assertTrue(drive.names.isEmpty(), "nothing was written")
    }

    @Test
    fun `after the passphrase changes on one phone, a new device joins with the new one and the others notice`() {
        val phone = Device("phone")
        val tablet = Device("tablet")
        val keyringFile = phone.joined.keyring
        val newPassphrase = Passphrase.random()
        val newKey = BackupKey.derive(newPassphrase)
        val keyring = { (readKeyring(drive, keyringFile) as Keyring.Decoded.Valid).keyring }
        assertEquals(KeyringStanding.ChangedHere, standing(keyring(), newKey, phone.joined.passphraseKey.salt))
        drive.update(keyringFile.id, Keyring.wrap(phone.joined.key, newKey).encode().toByteArray())

        val laptop =
            assertIs<Joined.Ready>(joinLibrary(drive, kept = null, passphrase = newPassphrase, startWith = null))

        assertEquals(phone.joined.key.id, laptop.key.id)
        assertEquals(
            KeyringStanding.ChangedElsewhere,
            standing(keyring(), tablet.joined.passphraseKey, tablet.joined.passphraseKey.salt),
        )
        tablet.sync.run()
    }

    @Test
    fun `a keyring asking for another scrypt cost is refused before anything derives`() {
        val text = Keyring.wrap(DataKey.random(), BackupKey.derive(passphrase)).encode()

        assertIs<Keyring.Decoded.Invalid>(Keyring.decode(text.replace("\"logN\": 16", "\"logN\": 25")))
    }

    @Test
    fun `a sync leaves this device's entry in the listing itself, with nothing to download`() {
        Device("Pixel 9a").sync.run()

        val entry = drive.list().single { it.name.startsWith(ChoiceSync.DEVICE_PREFIX) }

        assertEquals("Pixel 9a", ChoiceSync.DeviceEntry.of(entry.properties)?.name)
        assertEquals(0, entry.size)
    }
}
