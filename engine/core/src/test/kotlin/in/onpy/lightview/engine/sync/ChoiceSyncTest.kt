// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.MutableClock
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.backup.BackupKey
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
    private val passphrase = "123456789012345678901234567890"
    private val a = Fingerprint("a".repeat(64))

    /** One install of the library: its own choices, joined to [drive] with the passphrase. */
    private inner class Device(name: String) {
        val choices = UserData(testUser(), TestCatalog().db, clock).also { it.syncMirror() }
        private val key = assertIs<Joined.Ready>(joinLibrary(drive, kept = null, passphrase = passphrase)).key
        val sync = ChoiceSync(drive, key, choices, name, clock)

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
    fun `a wrong passphrase opens nothing`() {
        Device("phone")

        assertIs<Joined.WrongPassphrase>(joinLibrary(drive, kept = null, passphrase = "1".repeat(30)))
        assertIs<Joined.Ready>(joinLibrary(drive, kept = BackupKey.derive("2".repeat(30)), passphrase = passphrase))
    }
}
