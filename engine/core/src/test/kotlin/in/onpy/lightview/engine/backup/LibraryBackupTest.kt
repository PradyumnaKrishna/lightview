// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup

import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.user.AlbumName
import `in`.onpy.lightview.engine.user.FaceBox
import `in`.onpy.lightview.engine.user.FaceKey
import `in`.onpy.lightview.engine.user.Fingerprint
import `in`.onpy.lightview.engine.user.Mark
import kotlinx.coroutines.test.runTest
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class LibraryBackupTest {
    private fun PipelineHarness.backup() =
        LibraryBackup(catalog.db, kept, catalog.userData(user), files, clock, store::forget)

    private fun PipelineHarness.write(level: BackupLevel): ByteArray =
        ByteArrayOutputStream()
            .also {
                backup().write(
                    it,
                    level,
                    "test",
                    "test",
                    encrypted = true,
                ) { _, _ -> }
            }.toByteArray()

    private fun PipelineHarness.restore(file: ByteArray) =
        assertIs<LibraryBackup.Restored.Merged>(backup().restore(file.inputStream()))

    private fun PipelineHarness.fingerprint(locator: String): Fingerprint =
        Fingerprint(
            catalog.db.assetMetadataQueries
                .fingerprintsOf(listOf(catalog.assetAt(locator)!!.id))
                .executeAsOne()
                .fingerprint,
        )

    @Test
    fun `a phone restored from a complete backup shows the library and its choices without reading an original`() =
        runTest {
            val old = PipelineHarness()
            old.indexed("a.jpg", "b.jpg")
            val a = old.fingerprint("a.jpg")
            old.catalog.userData(old.user).mark(setOf(a), Mark.Favorite, on = true)
            val file = old.write(BackupLevel.Complete)

            val new = PipelineHarness(source = old.source)
            new.restore(file)
            new.list()
            val opens = old.source.opens
            new.readDetails()
            new.fetchPreviews()
            new.deriveThumbnails()

            assertEquals(opens, old.source.opens)
            assertEquals(setOf(a), new.catalog.userData(new.user).marked(setOf(a), Mark.Favorite))
        }

    @Test
    fun `a file moved since the backup takes its restored preview after one header read`() =
        runTest {
            val old = PipelineHarness()
            old.indexed("a.jpg")
            val file = old.write(BackupLevel.Complete)
            old.source.move("a.jpg", "moved/a.jpg")

            val new = PipelineHarness(source = old.source)
            new.restore(file)
            new.list()
            new.readDetails()
            val previews = new.fetchPreviews()

            assertEquals(0, previews.bytesRead)
        }

    @Test
    fun `restored data no file takes is dropped after a complete walk, and its choices stay`() =
        runTest {
            val old = PipelineHarness()
            old.indexed("a.jpg", "b.jpg")
            val b = old.fingerprint("b.jpg")
            old.catalog.userData(old.user).mark(setOf(b), Mark.Favorite, on = true)
            val file = old.write(BackupLevel.Details)
            old.source.remove("b.jpg")

            val new = PipelineHarness(source = old.source)
            new.restore(file)
            new.list()
            new.readDetails()

            assertEquals(1, new.backup().dropUnmatched())
            assertEquals(1, new.kept.contents().size)
            assertEquals(setOf(b), new.catalog.userData(new.user).marked(setOf(b), Mark.Favorite))
        }

    @Test
    fun `an unencrypted backup leaves out folders' crypt checks, an encrypted one keeps them`() {
        val phone = PipelineHarness()
        val check = "0123456789abcdef".repeat(2)
        phone.catalog.userData(phone.user).addFolder("drive-crypt", "root", "Library", cryptCheck = check)
        val text = { encrypted: Boolean ->
            val file = ByteArrayOutputStream()
            phone.backup().write(file, BackupLevel.Data, "test", "test", encrypted) { _, _ -> }
            ZipInputStream(file.toByteArray().inputStream()).use { zip ->
                generateSequence { zip.nextEntry }.joinToString { String(zip.readBytes()) }
            }
        }

        assertFalse(check in text(false))
        assertTrue(check in text(true))
    }

    @Test
    fun `a person's name and faces come back from an unencrypted backup`() {
        val old = PipelineHarness()
        val face = FaceKey(Fingerprint("a".repeat(64)), FaceBox(100, 120, 300, 380))
        val asha =
            old.catalog
                .userData(old.user)
                .people
                .create(listOf(face), AlbumName.parse("Asha"))
        val file =
            ByteArrayOutputStream().also {
                old.backup().write(it, BackupLevel.Data, "test", "test", encrypted = false) { _, _ -> }
            }

        val new = PipelineHarness()
        assertIs<LibraryBackup.Restored.Merged>(new.backup().restore(file.toByteArray().inputStream()))

        val people =
            new.catalog
                .userData(new.user)
                .people
                .folded()
        assertEquals("Asha", people.persons.getValue(asha).name)
        assertEquals(mapOf(face to true), people.faces.getValue(asha).mapValues { it.value.confirmed })
    }
}
