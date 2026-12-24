// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup.sync

import `in`.onpy.lightview.engine.MutableClock
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.backup.sync.crypto.DataKey
import `in`.onpy.lightview.engine.backup.sync.format.DeviceInfo
import `in`.onpy.lightview.engine.backup.sync.space.DriveSpace
import `in`.onpy.lightview.engine.backup.sync.space.FakeAppData
import `in`.onpy.lightview.engine.backup.sync.state.SyncStore
import `in`.onpy.lightview.engine.data.choices.FolderAccess
import `in`.onpy.lightview.engine.data.choices.Mark
import `in`.onpy.lightview.engine.data.choices.PHONE_KEY
import `in`.onpy.lightview.engine.data.choices.folderKey
import `in`.onpy.lightview.engine.data.choices.testChoices
import `in`.onpy.lightview.engine.data.identity.DisplayName
import `in`.onpy.lightview.engine.data.identity.Fingerprint
import `in`.onpy.lightview.engine.library.scan.Scanner
import `in`.onpy.lightview.engine.source.FakeMediaSource
import `in`.onpy.lightview.engine.source.FolderKind
import `in`.onpy.lightview.engine.source.crypt.ConfigCheck
import `in`.onpy.lightview.engine.source.crypt.CryptConfig
import `in`.onpy.lightview.engine.source.crypt.CryptKeys
import `in`.onpy.lightview.engine.testUser
import kotlinx.coroutines.test.runTest
import java.io.File
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class FolderSyncTest {
    private val drive = FakeAppData()
    private val clock = MutableClock()
    private val libraryKey = DataKey.random()
    private val key = folderKey(KIND, ROOT)

    private inner class Device(name: String) {
        val user = testUser()
        val catalog = TestCatalog()
        val choices = testChoices(user, catalog.db, clock).also { it.syncMirror() }
        private val sync =
            ChoiceSync(drive, libraryKey, choices, SyncStore(user), DeviceInfo(name, name, "test"), clock)

        fun sync() {
            sync.run()
        }

        fun shown() =
            catalog.db.librarySourceQueries
                .all()
                .executeAsList()
                .filter { it.kind == KIND }

        fun folders() = choices.folders.folded().byName

        fun later() = clock.advance(Duration.ofMinutes(1))
    }

    @Test
    fun `the phone's own folder and what it hides stay on that phone`() {
        val phone = Device("phone")
        val tablet = Device("tablet")
        phone.choices.folders.addFolder(FolderKind.Phone.dbValue, "", "phone")
        phone.choices.folders.skipHere(PHONE_KEY, "DCIM/Screenshots", skipped = true)
        phone.sync()
        tablet.sync()

        assertTrue(tablet.folders().isEmpty())
        assertEquals(emptyList(), phone.choices.log.ops())
        assertEquals(
            1,
            phone.catalog.db.librarySourceQueries
                .all()
                .executeAsList()
                .count { it.on_phone == 1L },
        )
    }

    @Test
    fun `a folder renamed on one device shows its new name on another`() {
        val phone = Device("phone")
        val tablet = Device("tablet")
        phone.choices.folders.addFolder(KIND, ROOT, "Library")
        phone.sync()
        tablet.sync()
        tablet.choices.folders.showFolder(key)

        phone.later()
        phone.choices.folders.renameFolder(key, DisplayName.parse("Holidays")!!)
        phone.sync()
        tablet.sync()

        assertEquals(listOf("Holidays"), tablet.shown().map { it.display_name })
    }

    @Test
    fun `a folder removed from the library goes from every device, and its choices stay`() {
        val phone = Device("phone")
        val tablet = Device("tablet")
        val a = Fingerprint("a".repeat(64))
        phone.choices.folders.addFolder(KIND, ROOT, "Library")
        phone.choices.marks.mark(setOf(a), Mark.Favorite, on = true)
        phone.sync()
        tablet.sync()
        tablet.choices.folders.showFolder(key)

        phone.later()
        phone.choices.folders.removeFolder(key, fromLibrary = true)
        phone.sync()
        tablet.sync()

        assertEquals(emptyList(), tablet.shown())
        assertEquals(emptyList(), tablet.folders())
        assertEquals(setOf(a), tablet.choices.marks.marked(setOf(a), Mark.Favorite))
    }

    @Test
    fun `a folder hidden everywhere stays hidden on another device`() =
        runTest {
            val phone = Device("phone")
            val tablet = Device("tablet")
            phone.choices.folders.addFolder(KIND, ROOT, "Library")
            // FakeMediaSource names each folder by its path.
            phone.choices.folders.excludeEverywhere(key, "trip", excluded = true)
            phone.sync()
            tablet.sync()
            tablet.choices.folders.showFolder(key)
            val folder = tablet.shown().single().id
            val files =
                FakeMediaSource().apply {
                    put("home/a.jpg")
                    put("trip/b.jpg")
                }

            Scanner(tablet.catalog.db).scan(folder, files)

            assertEquals(
                1,
                tablet.catalog.db.assetQueries
                    .countVisible(folder)
                    .executeAsOne(),
            )
        }

    @Test
    fun `a folder reconnected on one device moves on another, with its files and hidden folders`() =
        runTest {
            val phone = Device("phone")
            val tablet = Device("tablet")
            phone.choices.folders.addFolder(KIND, ROOT, "Library")
            phone.sync()
            tablet.sync()
            tablet.choices.folders.showFolder(key)
            tablet.choices.folders.skipHere(key, "private", skipped = true)
            val folder = tablet.shown().single().id
            Scanner(tablet.catalog.db).scan(
                folder,
                FakeMediaSource().apply {
                    put("home/a.jpg")
                    put("private/b.jpg")
                },
            )

            phone.later()
            phone.choices.folders.reconnectFolder(key, KIND, "folder-2", FolderAccess.NONE)
            phone.sync()
            tablet.sync()

            val moved = tablet.shown().single()
            assertEquals(folder to "folder-2", moved.id to moved.root)
            assertEquals(
                1,
                tablet.catalog.db.assetQueries
                    .countVisible(folder)
                    .executeAsOne(),
            )
            assertEquals(
                listOf("private"),
                tablet.catalog.db.librarySourceQueries
                    .skippedPaths(folder)
                    .executeAsList(),
            )
        }

    @Test
    fun `a rebuilt catalog keeps the library's folders as named`() {
        val user = testUser()
        val choices = testChoices(user, TestCatalog().db, clock).also { it.syncMirror() }
        choices.folders.addFolder(KIND, ROOT, "Library")
        clock.advance(Duration.ofMinutes(1))
        choices.folders.renameFolder(key, DisplayName.parse("Holidays")!!)

        val rebuilt = TestCatalog()
        testChoices(user, rebuilt.db, clock).syncMirror()

        assertEquals(
            listOf("Holidays"),
            rebuilt.db.librarySourceQueries
                .all()
                .executeAsList()
                .filter { it.kind == KIND }
                .map { it.display_name },
        )
    }

    @Test
    fun `a crypt folder's check, synced, refuses a config that doesn't open it`() {
        val phone = Device("phone")
        val tablet = Device("tablet")
        val opens = config("off")
        val other = config("standard")
        val keys = CryptKeys.derive(opens)
        phone.choices.folders.addFolder(
            "drive-crypt",
            ROOT,
            "Library",
            FolderAccess(null, null, ConfigCheck.value(opens, keys, ROOT)),
        )
        phone.sync()
        tablet.sync()

        val check = tablet.folders().single().cryptCheck!!

        assertTrue(ConfigCheck.fits(opens, keys, ROOT, check))
        assertFalse(ConfigCheck.fits(other, CryptKeys.derive(other), ROOT, check))
    }

    @Test
    fun `Drive space counts every file in app data, and the account's free space`() {
        val phone = Device("phone")
        phone.choices.marks.mark(setOf(Fingerprint("b".repeat(64))), Mark.Favorite, on = true)
        phone.sync()

        val space = DriveSpace.measure(drive, libraryKey, SyncStore(phone.user))

        assertEquals(drive.list().sumOf { it.size }, space.total)
        assertEquals(drive.free, space.free)
    }

    private fun config(remote: String): CryptConfig {
        val text = File(System.getProperty("lightview.crypt"), "$remote/rclone.conf").readText()
        return assertIs<CryptConfig.Parsed.Valid>(CryptConfig.parse(text)).config
    }

    private companion object {
        const val KIND = "fake"
        const val ROOT = "folder-1"
    }
}
