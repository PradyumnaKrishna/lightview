// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.folders
import `in`.onpy.lightview.engine.FakeMediaSource
import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.common.SecretStore
import `in`.onpy.lightview.engine.data.choices.Mark
import `in`.onpy.lightview.engine.data.identity.Fingerprint
import `in`.onpy.lightview.engine.library.scan.Scanner
import `in`.onpy.lightview.engine.source.FakePhoneMedia
import `in`.onpy.lightview.engine.source.PhoneSource
import `in`.onpy.lightview.engine.source.drive.Token
import `in`.onpy.lightview.engine.source.drive.TokenProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FoldersTest {
    private val pipeline = PipelineHarness()
    private val folders =
        Folders(
            pipeline.catalog.db,
            pipeline.choices,
            changed = {},
            secrets = NoSecret,
            tokens = SignedOut,
            sources = { _, _ -> FakeMediaSource() },
        )

    @Test
    fun `adding a folder twice keeps one copy`() {
        val first = folders.add("test", "root", "Test") as AddFolderResult.Added

        assertEquals(AddFolderResult.AlreadyAdded(first.sourceId), folders.add("test", "root", "Test"))
    }

    @Test
    fun `a removed folder leaves the library`() {
        val id = (folders.add("test", "root", "Test") as AddFolderResult.Added).sourceId

        folders.remove(id, fromLibrary = false)

        assertFalse(folders.exists(id))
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

            pipeline.choices.mark(setOf(fingerprint("trip/a.jpg")), Mark.Archived, true)
            pipeline.choices.mark(setOf(fingerprint("trip/b.jpg")), Mark.Hidden, true)

            assertEquals(1, folders.subfolders(pipeline.catalog.sourceId, "").single().photos)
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

            val listed = folders.subfolders(catalog.sourceId, "")

            assertEquals(listOf("DCIM/Camera", "Images", "Pictures/Camera"), listed.map { it.name })
            assertTrue(folders.lists(catalog.sourceId, "Pictures/WhatsApp/Media/Images"))
        }

    private object NoSecret : SecretStore {
        override fun save(text: String) = Unit

        override fun load(): String? = null

        override fun delete() = Unit
    }

    private object SignedOut : TokenProvider {
        override fun token() = Token.SignInNeeded

        override fun invalidate(token: String) = Unit
    }
}
