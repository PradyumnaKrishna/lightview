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
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChoiceSyncTest {
    private val drive = FakeAppData()
    private val clock = MutableClock()
    private val passphrase = Passphrase.parse("123456789012345678901234567890")!!
    private val a = Fingerprint("a".repeat(64))

    /** One install of the library: its own choices, joined to [drive] with the passphrase. */
    private inner class Device(name: String, data: AppData = drive) {
        val db = testUser()
        val choices = UserData(db, TestCatalog().db, clock).also { it.syncMirror() }
        val store = SyncStore(db)
        val joined =
            assertIs<Joined.Ready>(
                joinLibrary(drive, kept = null, passphrase = passphrase, startWith = BackupKey.derive(passphrase)),
            )
        val sync = ChoiceSync(data, joined.key, choices, store, DeviceInfo(name, name, "test"), clock)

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
        val db = testUser()
        val choices = UserData(db, TestCatalog().db, clock)
        val store = SyncStore(db)
        val devices = { store.peers().map { it.name } }
        // A state from before libraries were recorded is the library's it joins next.
        choices.startSyncStream("stream")
        store.batchMerged("tablet", 0)
        store.sawPlainEntry("file", "tablet", "Galaxy Tab", clock.instant(), clock.instant())
        choices.joinedLibrary("library-1")
        assertEquals(listOf("Galaxy Tab"), devices())

        choices.joinedLibrary("library-1")
        assertEquals(listOf("Galaxy Tab"), devices())

        choices.joinedLibrary("library-2")
        assertEquals(emptyList(), devices())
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
    fun `a pull longer than a slice finishes over several, reading each batch once`() {
        val phone = Device("phone")
        val tablet = Device("tablet")
        tablet.sync.run()
        val items = (0 until 250).map { Fingerprint("%064x".format(it)) }.toSet()
        items.forEach {
            phone.choices.mark(setOf(it), Mark.Favorite, on = true)
            phone.sync.run()
        }

        var slices = 0
        do {
            val before = drive.reads.values.sum()
            val slice = tablet.sync.run(stopped = { drive.reads.values.sum() - before >= 40 })
        } while (slice.stopped && ++slices < 20)

        assertEquals(items, tablet.choices.marked(items, Mark.Favorite))
        val batches = drive.list().filter { phone.joined.key.kindOf(it) == FileKind.Ops }.map { it.id }
        assertEquals(batches.size, batches.sumOf { drive.reads[it] ?: 0 })
    }

    @Test
    fun `a first run says what it read, by kind`() {
        val phone = Device("phone")
        repeat(3) {
            phone.choices.mark(setOf(Fingerprint("%064x".format(it))), Mark.Favorite, on = true)
            phone.sync.run()
        }

        val read = Device("tablet").sync.run().read

        assertEquals(3, read["batch"])
        assertEquals(1, read["entry"])
    }

    @Test
    fun `a file deleted between listing and reading counts as removed, not as a failure`() {
        val phone = Device("phone")
        phone.choices.mark(setOf(a), Mark.Favorite, on = true)
        phone.sync.run()
        val batch = drive.list().single { phone.joined.key.kindOf(it) == FileKind.Ops }
        // Its writer deletes it (a copy covers it) right after this device listed it.
        val deletedAfterListing =
            object : AppData by drive {
                override fun list(prefix: String) =
                    drive.list(prefix).also { drive.file(batch.id)?.let { drive.delete(it.id) } }
            }

        val tablet = Device("tablet", deletedAfterListing)
        val report = tablet.sync.run()

        assertEquals(0, report.damaged)
        assertNull(tablet.store.fileNamed(batch.name))
        assertEquals(emptyList(), tablet.store.waiting(stamp = ""))
    }

    @Test
    fun `two installs writing the same batch before one starts afresh are both merged`() {
        val b = Fingerprint("b".repeat(64))
        // The copy listed nothing before it published: it hasn't seen the phone's entry yet.
        val blind =
            object : AppData by drive {
                override fun list(prefix: String) = emptyList<AppDataFile>()

                override fun changes(token: String) = AppDataChanges(emptyList(), emptyList(), token, more = false)
            }
        val phone = Device("phone").also { it.choices.startSyncStream("copied") }
        val copy = Device("copy", blind).also { it.choices.startSyncStream("copied") }
        val tablet = Device("tablet")
        phone.choices.mark(setOf(a), Mark.Favorite, on = true)
        phone.sync.run()
        tablet.sync.run()

        copy.choices.mark(setOf(b), Mark.Favorite, on = true)
        copy.sync.run()
        tablet.sync.run()

        assertEquals(setOf(a, b), tablet.choices.marked(setOf(a, b), Mark.Favorite))
    }

    @Test
    fun `a file swapped for another is refused, not merged`() {
        val phone = Device("phone")
        phone.choices.mark(setOf(a), Mark.Favorite, on = true)
        phone.sync.run()
        clock.advance(Duration.ofMinutes(1))
        phone.choices.mark(setOf(a), Mark.Hidden, on = true)
        phone.sync.run()
        val batches = drive.list().filter { phone.joined.key.kindOf(it) == FileKind.Ops }.map { it.id }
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
        assertEquals(
            KeyringStanding.ChangedHere,
            standing(keyring(), newKey, phone.joined.passphraseKey.salt, phone.joined.key),
        )
        drive.update(keyringFile.id, Keyring.wrap(phone.joined.key, newKey).encode().toByteArray())

        val laptop =
            assertIs<Joined.Ready>(joinLibrary(drive, kept = null, passphrase = newPassphrase, startWith = null))

        assertEquals(phone.joined.key.id, laptop.key.id)
        assertEquals(
            KeyringStanding.ChangedElsewhere,
            standing(keyring(), tablet.joined.passphraseKey, tablet.joined.passphraseKey.salt, tablet.joined.key),
        )
        tablet.sync.run()
    }

    @Test
    fun `a keyring damaged under the library's salt is damaged to the devices joined, not in step`() {
        val phone = Device("phone")
        val keyring = (readKeyring(drive, phone.joined.keyring) as Keyring.Decoded.Valid).keyring
        val text = keyring.encode()
        val wrapped =
            org.json
                .JSONObject(text)
                .getJSONArray("keys")
                .getJSONObject(0)
                .getString("wrapped")
        val damaged = text.replace(wrapped, wrapped.reversed())

        val read = (Keyring.decode(damaged) as Keyring.Decoded.Valid).keyring

        assertEquals(
            KeyringStanding.Damaged,
            standing(read, phone.joined.passphraseKey, phone.joined.passphraseKey.salt, phone.joined.key),
        )
    }

    @Test
    fun `a keyring asking for another scrypt cost is refused before anything derives`() {
        val text = Keyring.wrap(DataKey.random(), BackupKey.derive(passphrase)).encode()

        assertIs<Keyring.Decoded.Invalid>(Keyring.decode(text.replace("\"logN\": 16", "\"logN\": 25")))
    }

    @Test
    fun `a keyring a newer app made is refused as needing an update, not as damaged`() {
        val text = Keyring.wrap(DataKey.random(), BackupKey.derive(passphrase)).encode()
        val newer = text.replace(Regex("\"readVersion\": *\\d+"), "\"readVersion\": 99")

        assertEquals(Keyring.Decoded.Invalid(TurnOnRefusal.NewerApp), Keyring.decode(newer))
    }

    @Test
    fun `an entry gone back to an older state is reported as a rollback, naming the device`() {
        val phone = Device("Pixel 9a")
        val tablet = Device("Galaxy Tab")
        phone.sync.run()
        val entry = drive.list().single { phone.joined.key.kindOf(it) == FileKind.Device }
        val older = drive.read(entry.id, Long.MAX_VALUE)!!
        clock.advance(Duration.ofHours(7))
        phone.sync.run()
        tablet.sync.run()

        drive.update(entry.id, older)

        assertEquals("Pixel 9a", tablet.sync.run().rolledBack)
    }

    @Test
    fun `an older entry put back after its file was deleted is still a rollback`() {
        val phone = Device("Pixel 9a")
        val tablet = Device("Galaxy Tab")
        phone.sync.run()
        val entry = drive.list().single { phone.joined.key.kindOf(it) == FileKind.Device }
        val older = drive.read(entry.id, Long.MAX_VALUE)!!
        clock.advance(Duration.ofHours(7))
        phone.sync.run()
        tablet.sync.run()

        drive.delete(entry.id)
        tablet.sync.run()
        drive.create(entry.name, older, entry.properties)

        assertEquals("Pixel 9a", tablet.sync.run().rolledBack)
    }

    @Test
    fun `an entry under another device's name is refused`() {
        val phone = Device("Pixel 9a")
        val tablet = Device("Galaxy Tab")
        phone.sync.run()
        tablet.sync.run()
        val entries = drive.list().filter { phone.joined.key.kindOf(it) == FileKind.Device }.map { it.id }

        drive.swap(entries[0], entries[1])
        val laptop = Device("Laptop")
        val report = laptop.sync.run()

        assertEquals(2, report.damaged)
        assertEquals(listOf("Laptop"), laptop.store.peers().map { it.name })
    }

    @Test
    fun `a file planted larger than its kind holds is refused unread, and the sync goes on`() {
        val phone = Device("phone")
        val planted = (FileKind.LEGACY_MOST + 1).toInt()
        drive.create("f".repeat(64), ByteArray(planted))

        val report = phone.sync.run()

        assertEquals(1, report.damaged)
        assertTrue(drive.bytesRead < planted)
    }
}
