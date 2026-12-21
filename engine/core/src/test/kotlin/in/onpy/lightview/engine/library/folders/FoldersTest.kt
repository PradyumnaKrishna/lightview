// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.folders
import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.browse.FakePhoneMedia
import `in`.onpy.lightview.engine.common.SecretStore
import `in`.onpy.lightview.engine.data.choices.Mark
import `in`.onpy.lightview.engine.data.identity.Fingerprint
import `in`.onpy.lightview.engine.library.connections.FakeAuth
import `in`.onpy.lightview.engine.library.scan.Scanner
import `in`.onpy.lightview.engine.source.Encryption
import `in`.onpy.lightview.engine.source.FolderKind
import `in`.onpy.lightview.engine.source.PhoneSource
import `in`.onpy.lightview.engine.source.drive.FakeDrive
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
    fun `the crypt config is forgotten once the last encrypted folder goes, and not for a plain folder`() =
        runBlocking {
            var deleted = 0
            val secrets =
                object : SecretStore {
                    override fun save(text: String) = Unit

                    override fun load(): String? = null

                    override fun delete() {
                        deleted++
                    }
                }
            val folders = testFolders(pipeline.catalog.db, pipeline.choices.folders, secrets = secrets)
            val crypt = (folders.add(FolderKind.DriveCrypt.dbValue, "c", "Crypt") as AddFolderResult.Added).sourceId
            val last = (folders.add(FolderKind.DriveCrypt.dbValue, "d", "Crypt 2") as AddFolderResult.Added).sourceId
            val plain = (folders.add(FolderKind.Drive.dbValue, "p", "Plain") as AddFolderResult.Added).sourceId

            folders.remove(crypt, fromLibrary = false)
            assertEquals(0, deleted)
            folders.remove(last, fromLibrary = false)
            assertEquals(1, deleted)
            folders.remove(plain, fromLibrary = false)
            assertEquals(1, deleted)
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
                val photos = folders.addDrive(server.id("Photos"), "Photos", Encryption.None) as AddFolderResult.Added
                val other = folders.addDrive(server.id("Other"), "Other", Encryption.None) as AddFolderResult.Added
                val inside = AddFolderResult.Overlaps(photos.sourceId, inside = true)

                assertEquals(inside, folders.addDrive(server.id("Photos/Trip"), "Trip", Encryption.None))
                assertEquals(inside, folders.reconnect(other.sourceId, server.id("Photos/Trip"), Encryption.None))
            }
        }

    @Test
    fun `a folder's tile counts only the photos its page shows`() =
        runBlocking {
            pipeline.indexed("trip/a.jpg", "trip/b.jpg", "trip/c.jpg")
            val fingerprint = { locator: String ->
                Fingerprint(
                    pipeline.catalog.db.assetMetadataQueries
                        .fingerprintsOf(listOf(pipeline.catalog.assetAt(locator)!!.id))
                        .executeAsOne()
                        .fingerprint!!,
                )
            }

            pipeline.choices.marks.mark(setOf(fingerprint("trip/a.jpg")), Mark.Archived, true)
            pipeline.choices.marks.mark(setOf(fingerprint("trip/b.jpg")), Mark.Hidden, true)

            val tile = folders.subfolders.subfolders(pipeline.catalog.sourceId, "").single()
            assertEquals(1, tile.photos)
        }

    @Test
    fun `the phone's folders are the ones holding photos, in one flat list`() =
        runBlocking {
            val catalog = pipeline.catalog
            catalog.driver.execute(null, "UPDATE library_source SET on_phone = 1", 0)
            val media = FakePhoneMedia()
            media.add("DCIM/Camera", "a.jpg")
            media.add("Pictures/Camera", "b.jpg")
            media.add("Pictures/WhatsApp/Media/Images", "c.jpg")
            Scanner(catalog.db).scan(catalog.sourceId, PhoneSource(media))

            val listed = folders.subfolders.subfolders(catalog.sourceId, "")

            assertEquals(listOf("DCIM/Camera", "Images", "Pictures/Camera"), listed.map { it.name })
            assertTrue(folders.subfolders.lists(catalog.sourceId, "Pictures/WhatsApp/Media/Images"))
        }
}
