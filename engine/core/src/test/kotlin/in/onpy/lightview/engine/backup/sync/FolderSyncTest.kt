// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup.sync

import `in`.onpy.lightview.engine.FakeMediaSource
import `in`.onpy.lightview.engine.MutableClock
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.backup.sync.crypto.DataKey
import `in`.onpy.lightview.engine.backup.sync.format.DeviceInfo
import `in`.onpy.lightview.engine.backup.sync.space.DriveSpace
import `in`.onpy.lightview.engine.backup.sync.space.FakeAppData
import `in`.onpy.lightview.engine.backup.sync.state.SyncStore
import `in`.onpy.lightview.engine.data.choices.DisplayName
import `in`.onpy.lightview.engine.data.choices.KIND_PHONE
import `in`.onpy.lightview.engine.data.choices.Mark
import `in`.onpy.lightview.engine.data.choices.PHONE_KEY
import `in`.onpy.lightview.engine.data.choices.UserData
import `in`.onpy.lightview.engine.data.choices.folderKey
import `in`.onpy.lightview.engine.data.identity.Fingerprint
import `in`.onpy.lightview.engine.library.scan.Scanner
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
        val choices = UserData(user, catalog.db, clock).also { it.syncMirror() }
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

        fun later() = clock.advance(Duration.ofMinutes(1))
    }

    @Test
    fun `the phone's own folder and what it hides stay on that phone`() {
        val phone = Device("phone")
        val tablet = Device("tablet")
        phone.choices.addFolder(KIND_PHONE, "", "phone", cryptCheck = null)
        phone.choices.skipHere(PHONE_KEY, "DCIM/Screenshots", skipped = true)
        phone.sync()
        tablet.sync()

        assertTrue(tablet.choices.libraryFolders().isEmpty())
        assertTrue(phone.choices.log().isEmpty())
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
        phone.choices.addFolder(KIND, ROOT, "Library", cryptCheck = null)
        phone.sync()
        tablet.sync()
        tablet.choices.showFolder(key)

        phone.later()
        phone.choices.renameFolder(key, DisplayName.parse("Holidays")!!)
        phone.sync()
        tablet.sync()

        assertEquals(listOf("Holidays"), tablet.shown().map { it.display_name })
    }

    @Test
    fun `a folder removed from the library goes from every device, and its choices stay`() {
        val phone = Device("phone")
        val tablet = Device("tablet")
        val a = Fingerprint("a".repeat(64))
        phone.choices.addFolder(KIND, ROOT, "Library", cryptCheck = null)
        phone.choices.mark(setOf(a), Mark.Favorite, on = true)
        phone.sync()
        tablet.sync()
        tablet.choices.showFolder(key)

        phone.later()
        phone.choices.removeFolder(key, fromLibrary = true)
        phone.sync()
        tablet.sync()

        assertEquals(emptyList(), tablet.shown())
        assertEquals(emptyList(), tablet.choices.libraryFolders())
        assertEquals(setOf(a), tablet.choices.marked(setOf(a), Mark.Favorite))
    }

    @Test
    fun `a folder hidden everywhere stays hidden on another device`() =
        runTest {
            val phone = Device("phone")
            val tablet = Device("tablet")
            phone.choices.addFolder(KIND, ROOT, "Library", cryptCheck = null)
            // FakeMediaSource names each folder by its path.
            phone.choices.excludeEverywhere(key, "trip", excluded = true)
            phone.sync()
            tablet.sync()
            tablet.choices.showFolder(key)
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
            phone.choices.addFolder(KIND, ROOT, "Library", cryptCheck = null)
            phone.sync()
            tablet.sync()
            tablet.choices.showFolder(key)
            tablet.choices.skipHere(key, "private", skipped = true)
            val folder = tablet.shown().single().id
            Scanner(tablet.catalog.db).scan(
                folder,
                FakeMediaSource().apply {
                    put("home/a.jpg")
                    put("private/b.jpg")
                },
            )

            phone.later()
            phone.choices.reconnectFolder(key, KIND, "folder-2", cryptCheck = null)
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
        val choices = UserData(user, TestCatalog().db, clock).also { it.syncMirror() }
        choices.addFolder(KIND, ROOT, "Library", cryptCheck = null)
        clock.advance(Duration.ofMinutes(1))
        choices.renameFolder(key, DisplayName.parse("Holidays")!!)

        val rebuilt = TestCatalog()
        UserData(user, rebuilt.db, clock).syncMirror()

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
        phone.choices.addFolder("drive-crypt", ROOT, "Library", ConfigCheck.value(opens, keys, ROOT))
        phone.sync()
        tablet.sync()

        val check =
            tablet.choices
                .libraryFolders()
                .single()
                .cryptCheck!!

        assertTrue(ConfigCheck.fits(opens, keys, ROOT, check))
        assertFalse(ConfigCheck.fits(other, CryptKeys.derive(other), ROOT, check))
    }

    @Test
    fun `Drive space counts every file in app data, and the account's free space`() {
        val phone = Device("phone")
        phone.choices.mark(setOf(Fingerprint("b".repeat(64))), Mark.Favorite, on = true)
        phone.sync()

        val space = DriveSpace.measure(drive, libraryKey, SyncStore(phone.user))

        assertEquals(drive.list().sumOf { it.size }, space.total)
        assertEquals(drive.free, space.free)
    }

    private fun config(remote: String): CryptConfig {
        val text = File(javaClass.getResource("/crypt/$remote/rclone.conf")!!.toURI()).readText()
        return assertIs<CryptConfig.Parsed.Valid>(CryptConfig.parse(text)).config
    }

    private companion object {
        const val KIND = "fake"
        const val ROOT = "folder-1"
    }
}
