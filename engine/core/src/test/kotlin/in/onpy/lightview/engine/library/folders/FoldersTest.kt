// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.folders
import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.browse.FakePhoneMedia
import `in`.onpy.lightview.engine.browse.timeline.ItemQuery
import `in`.onpy.lightview.engine.browse.timeline.Timeline
import `in`.onpy.lightview.engine.common.SecretStore
import `in`.onpy.lightview.engine.data.choices.FolderAccess
import `in`.onpy.lightview.engine.data.choices.Mark
import `in`.onpy.lightview.engine.data.identity.Fingerprint
import `in`.onpy.lightview.engine.library.connections.CryptImport
import `in`.onpy.lightview.engine.library.connections.FakeAuth
import `in`.onpy.lightview.engine.library.scan.Scanner
import `in`.onpy.lightview.engine.smart.people.PersonMoves
import `in`.onpy.lightview.engine.source.FolderKind
import `in`.onpy.lightview.engine.source.PhoneSource
import `in`.onpy.lightview.engine.source.check
import `in`.onpy.lightview.engine.source.drive.FakeDrive
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FoldersTest {
    private val pipeline = PipelineHarness()
    private val folders = testFolders(pipeline.catalog.db, pipeline.choices.folders)

    @Test
    fun `adding a folder twice keeps one copy`() =
        runBlocking {
            val first = folders.add("test", "root", "Test") as AddFolderResult.Added

            assertEquals(AddFolderResult.AlreadyAdded(first.sourceId), folders.add("test", "root", "Test"))
        }

    @Test
    fun `a removed folder leaves the library`() =
        runBlocking {
            val id = (folders.add("test", "root", "Test") as AddFolderResult.Added).sourceId

            folders.remove(id, fromLibrary = false)

            assertFalse(folders.subfolders.exists(id))
        }

    @Test
    fun `the folder commands ask the reader of the folder's kind`() =
        runBlocking {
            val asked = mutableListOf<FolderKind?>()
            val folders = testFolders(pipeline.catalog.db, pipeline.choices.folders, askReader = { asked += it })

            val phone = (folders.addPhone() as AddFolderResult.Added).sourceId
            folders.addPhone()
            folders.remove(phone, fromLibrary = true)
            folders.add("test", "root", "Test")

            assertEquals(listOf(FolderKind.Phone, FolderKind.Phone, FolderKind.Phone, null), asked)
        }

    @Test
    fun `a Drive folder inside one already added is refused, when added and when reconnected`(
        @TempDir drive: File,
    ): Unit =
        runBlocking {
            File(drive, "Photos/Trip").mkdirs()
            File(drive, "Other").mkdirs()
            FakeDrive(drive).use { server ->
                val folders =
                    testFolders(pipeline.catalog.db, pipeline.choices.folders, FakeAuth(server.token), server.api)
                val photos =
                    folders.addDrive(
                        USER,
                        server.id("Photos"),
                        "Photos",
                        cryptKey = null,
                    ) as AddFolderResult.Added
                val other =
                    folders.addDrive(
                        USER,
                        server.id("Other"),
                        "Other",
                        cryptKey = null,
                    ) as AddFolderResult.Added
                val inside = AddFolderResult.Overlaps(photos.sourceId, inside = true)

                assertEquals(inside, folders.addDrive(USER, server.id("Photos/Trip"), "Trip", cryptKey = null))
                assertEquals(inside, folders.reconnect(other.sourceId, USER, server.id("Photos/Trip"), cryptKey = null))
            }
        }

    @Test
    fun `a shared folder one account reads is not taken over by another`(
        @TempDir drive: File,
    ): Unit =
        runBlocking {
            File(drive, "Shared").mkdirs()
            File(drive, "Moved").mkdirs()
            FakeDrive(drive).use { server ->
                val other = "other@example.com"
                val auth = FakeAuth(server.token, USER, other)
                val folders = testFolders(pipeline.catalog.db, pipeline.choices.folders, auth, server.api)
                val shared = folders.addDrive(USER, server.id("Shared"), "Shared", null) as AddFolderResult.Added
                val moved = folders.addDrive(other, server.id("Moved"), "Moved", null) as AddFolderResult.Added

                val taken = folders.reconnect(moved.sourceId, other, server.id("Shared"), cryptKey = null)

                assertEquals(AddFolderResult.AlreadyAdded(shared.sourceId), taken)
                assertEquals(USER, folders.accountOf(shared.sourceId))
            }
        }

    @Test
    fun `My Drive is kept by its own ID, as its alias names every account's`(
        @TempDir drive: File,
    ): Unit =
        runBlocking {
            FakeDrive(drive).use { server ->
                val folders =
                    testFolders(pipeline.catalog.db, pipeline.choices.folders, FakeAuth(server.token), server.api)
                val older = folders.add(FolderKind.Drive.dbValue, "root", "Older", FolderAccess(USER, null, null))
                val again = folders.addDrive(USER, "root", "My Drive", cryptKey = null)
                folders.remove((older as AddFolderResult.Added).sourceId, fromLibrary = true)
                val added = folders.addDrive(USER, "root", "My Drive", cryptKey = null) as AddFolderResult.Added

                assertEquals(AddFolderResult.AlreadyAdded(older.sourceId), again)
                val row =
                    pipeline.catalog.db.librarySourceQueries
                        .byId(added.sourceId)
                        .executeAsOne()
                assertEquals(FakeDrive.MY_DRIVE, row.root)
            }
        }

    @Test
    fun `a folder is read through its own account`(
        @TempDir drive: File,
    ): Unit =
        runBlocking {
            File(drive, "Shared").mkdirs()
            FakeDrive(drive).use { server ->
                val other = "other@example.com"
                val auth = FakeAuth(server.token, USER, other).apply { refused = setOf(USER) }
                val folders = testFolders(pipeline.catalog.db, pipeline.choices.folders, auth, server.api)

                assertIs<AddFolderResult.FolderUnreadable>(folders.addDrive(USER, server.id("Shared"), "Shared", null))
                val added = folders.addDrive(other, server.id("Shared"), "Shared", null) as AddFolderResult.Added
                assertNull(folders.sources.of(added.sourceId).check())
            }
        }

    @Test
    fun `a folder other devices read through another account is not taken over from here`(
        @TempDir drive: File,
    ): Unit =
        runBlocking {
            File(drive, "Shared").mkdirs()
            FakeDrive(drive).use { server ->
                val other = "other@example.com"
                val folders =
                    testFolders(
                        pipeline.catalog.db,
                        pipeline.choices.folders,
                        FakeAuth(server.token, USER, other),
                        server.api,
                    )
                val shared = folders.addDrive(USER, server.id("Shared"), "Shared", null) as AddFolderResult.Added
                folders.remove(shared.sourceId, fromLibrary = false)

                val taken = folders.addDrive(other, server.id("Shared"), "Shared", null)

                assertEquals(AddFolderResult.InLibrary, taken)
                assertEquals(USER, folders.notShown().single().account)
            }
        }

    @Test
    fun `another config replaces a folder's only once it opens its files`(
        @TempDir drive: File,
    ): Unit =
        runBlocking {
            val cases = File(System.getProperty("lightview.crypt"))
            File(cases, "standard/cipher").copyRecursively(File(drive, "Vault"))
            FakeDrive(drive).use { server ->
                var kept: String? = null
                val secrets =
                    object : SecretStore {
                        override fun save(text: String) {
                            kept = text
                        }

                        override fun load() = kept

                        override fun delete() {
                            kept = null
                        }
                    }
                val auth = FakeAuth(server.token)
                val choices = pipeline.choices.folders
                val folders = testFolders(pipeline.catalog.db, choices, auth, server.api, secrets = secrets)
                val import = { case: String ->
                    (folders.crypt.import(File(cases, "$case/rclone.conf").readText()) as CryptImport.Remotes)
                        .remotes
                        .single()
                        .key
                }
                val opens = import("standard")
                val vault = folders.addDrive(USER, server.id("Vault"), "Vault", opens) as AddFolderResult.Added

                assertEquals(ReplaceConfigResult.DoesNotOpen, folders.encrypted.replace(vault.sourceId, import("off")))
                assertEquals(opens, folders.encrypted.configOf(vault.sourceId)?.key)
            }
        }

    @Test
    fun `a hidden folder's own page shows its photos, and nothing else does`() =
        runBlocking {
            pipeline.indexed("trip/a.jpg", "b.jpg")
            val id = pipeline.catalog.sourceId
            pipeline.catalog.db.librarySourceQueries
                .skip(id, "trip")
            val timeline = Timeline(pipeline.catalog.db, pipeline.files, PersonMoves())

            assertEquals(listOf("a.jpg"), timeline.items(ItemQuery.Folder(id, "trip")).map { it.name })
            assertEquals(listOf("b.jpg"), timeline.items(ItemQuery.Timeline).map { it.name })
        }

    @Test
    fun `a folder whose photos are all archived is not listed`() =
        runBlocking {
            pipeline.indexed("trip/a.jpg", "other/b.jpg")
            val fingerprint =
                pipeline.catalog.db.assetMetadataQueries
                    .fingerprintsOf(listOf(pipeline.catalog.assetAt("trip/a.jpg")!!.id))
                    .executeAsOne()
                    .fingerprint!!

            pipeline.choices.marks.mark(setOf(Fingerprint(fingerprint)), Mark.Archived, true)

            assertEquals(listOf("other"), folders.subfolders.subfolders(pipeline.catalog.sourceId, "").map { it.name })
        }

    @Test
    fun `the phone's folders are the ones holding photos, in one flat list`() =
        runBlocking {
            val catalog = pipeline.catalog
            catalog.driver.execute(null, "UPDATE folder SET on_phone = 1", 0)
            val media = FakePhoneMedia()
            media.add("DCIM/Camera", "a.jpg")
            media.add("Pictures/Camera", "b.jpg")
            media.add("Pictures/WhatsApp/Media/Images", "c.jpg")
            Scanner(catalog.db).scan(catalog.sourceId, PhoneSource(media))

            val listed = folders.subfolders.subfolders(catalog.sourceId, "")

            assertEquals(listOf("DCIM/Camera", "Images", "Pictures/Camera"), listed.map { it.name })
            assertTrue(folders.subfolders.lists(catalog.sourceId, "Pictures/WhatsApp/Media/Images"))
            assertFalse(folders.subfolders.lists(catalog.sourceId, ""))
            assertFalse(folders.subfolders.lists(catalog.sourceId, "Pictures"))
            assertFalse(folders.subfolders.lists(catalog.sourceId, "Pictures/WhatsApp/Media"))
        }

    @Test
    fun `lists matches Drive folders and prefixes without false positives on siblings or empty paths`() =
        runBlocking {
            pipeline.indexed("2024/Trip/a.jpg", "2024/Trip2/b.jpg")
            val id = pipeline.catalog.sourceId

            assertTrue(folders.subfolders.lists(id, "2024"))
            assertTrue(folders.subfolders.lists(id, "2024/Trip"))
            assertFalse(folders.subfolders.lists(id, ""))
            assertFalse(folders.subfolders.lists(id, "202"))
            assertFalse(folders.subfolders.lists(id, "2024/Tri"))
            assertFalse(folders.subfolders.lists(id, "2025"))

            folders.subfolders.show(id, "2024/Trip", shown = false, everywhere = false)
            assertTrue(folders.subfolders.lists(id, "2024/Trip"))
        }

    @Test
    fun `toggling a phone folder diffs only the changed source's skipped rows`() =
        runBlocking {
            val driveId = (folders.add("drive-plain", "root-2", "Drive") as AddFolderResult.Added).sourceId
            folders.subfolders.show(driveId, "2024", shown = false, everywhere = false)

            val phoneId = (folders.addPhone() as AddFolderResult.Added).sourceId
            val media = FakePhoneMedia().apply { add("DCIM/Camera", "p.jpg") }
            Scanner(pipeline.catalog.db).scan(phoneId, PhoneSource(media))

            folders.subfolders.show(phoneId, "DCIM/Camera", shown = false, everywhere = false)
            assertEquals(
                listOf("2024"),
                pipeline.catalog.db.librarySourceQueries
                    .skippedPaths(driveId)
                    .executeAsList(),
            )
            assertEquals(
                listOf("DCIM/Camera"),
                pipeline.catalog.db.librarySourceQueries
                    .skippedPaths(phoneId)
                    .executeAsList(),
            )

            folders.subfolders.show(phoneId, "DCIM/Camera", shown = true, everywhere = false)
            assertEquals(
                listOf("2024"),
                pipeline.catalog.db.librarySourceQueries
                    .skippedPaths(driveId)
                    .executeAsList(),
            )
            assertEquals(
                emptyList(),
                pipeline.catalog.db.librarySourceQueries
                    .skippedPaths(phoneId)
                    .executeAsList(),
            )
        }

    private companion object {
        const val USER = "user@example.com"
    }
}
