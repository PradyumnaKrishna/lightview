// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup.file
import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.data.choices.ChoiceLogFile
import `in`.onpy.lightview.engine.data.choices.Mark
import `in`.onpy.lightview.engine.data.choices.UserData
import `in`.onpy.lightview.engine.data.choices.logOldAlbum
import `in`.onpy.lightview.engine.data.identity.Fingerprint
import `in`.onpy.lightview.engine.smart.people.choiceFaces
import `in`.onpy.lightview.engine.smart.people.makeEveryChoice
import kotlinx.coroutines.test.runTest
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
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

    private fun asMadeBy051(file: ByteArray): ByteArray =
        ByteArrayOutputStream()
            .also { out ->
                ZipOutputStream(out).use { zip ->
                    ZipInputStream(file.inputStream()).use { input ->
                        generateSequence { input.nextEntry }.forEach { entry ->
                            val bytes = input.readBytes()
                            zip.putNextEntry(ZipEntry(entry.name))
                            zip.write(
                                when (entry.name) {
                                    "manifest.json" -> {
                                        bytes
                                            .decodeToString()
                                            .replace(Regex("\"version\":\\s*3"), "\"version\":2")
                                            .replace(Regex("\"readVersion\":\\s*3"), "\"readVersion\":2")
                                            .toByteArray()
                                    }

                                    "choices.json" -> {
                                        bytes
                                            .decodeToString()
                                            .replace(Regex("\"version\":\\s*${ChoiceLogFile.VERSION}"), "\"version\":5")
                                            .replace(
                                                Regex("\"readVersion\":\\s*${ChoiceLogFile.READ_VERSION}"),
                                                "\"readVersion\":2",
                                            ).toByteArray()
                                    }

                                    else -> {
                                        bytes
                                    }
                                },
                            )
                            zip.closeEntry()
                        }
                    }
                }
            }.toByteArray()

    @Test
    fun `a backup file made by 0_5_1 restores without its albums, and a newer version's choices file is refused`() =
        runTest {
            val old = PipelineHarness()
            old.indexed("a.jpg", "b.jpg")
            val (a, b) = listOf("a.jpg", "b.jpg").map { old.fingerprint(it) }
            val data = old.catalog.userData(old.user)
            data.mark(setOf(a), Mark.Favorite, on = true)
            data.mark(setOf(b), Mark.Hidden, on = true)
            old.user.logOldAlbum(a, at = 1)
            val file = asMadeBy051(old.write(BackupLevel.Details))

            val new = PipelineHarness(source = old.source)
            new.restore(file)

            val restored = new.catalog.userData(new.user)
            assertEquals(data.snapshot(), restored.snapshot())
            assertTrue(restored.log().none { it.field in UserData.RETIRED })
            assertEquals(2, new.kept.contents().size)
            assertEquals(
                ChoiceLogFile.Decoded.Invalid(BackupRefusal.MadeByNewer),
                ChoiceLogFile.decode(
                    """{"format": "lightview-choices", "version": 9, "readVersion": 9, "ops": []}""",
                    ChoiceLogFile.OLDEST_FILE,
                ),
            )
        }

    /** As backups carried the header blocks kept beside each dump. */
    private fun withHeaderBlocks(file: ByteArray): ByteArray =
        ByteArrayOutputStream()
            .also { out ->
                ZipOutputStream(out).use { zip ->
                    ZipInputStream(file.inputStream()).use { input ->
                        generateSequence { input.nextEntry }.forEach { entry ->
                            var bytes = input.readBytes()
                            if (entry.name.endsWith("/record.json")) {
                                bytes =
                                    bytes
                                        .decodeToString()
                                        .replaceFirst(
                                            "{",
                                            """{"header":{"blocks":[0]},""",
                                        ).toByteArray()
                                zip.putNextEntry(ZipEntry(entry.name.replace("record.json", "header.bin")))
                                zip.write(ByteArray(1000))
                                zip.closeEntry()
                            }
                            zip.putNextEntry(ZipEntry(entry.name))
                            zip.write(bytes)
                            zip.closeEntry()
                        }
                    }
                }
            }.toByteArray()

    @Test
    fun `a backup with header blocks restores its details without them`() =
        runTest {
            val old = PipelineHarness()
            old.indexed("a.jpg", "b.jpg")
            val file = withHeaderBlocks(old.write(BackupLevel.Details))

            val new = PipelineHarness(source = old.source)
            val restored = new.restore(file)
            new.list()
            val opens = old.source.opens
            new.readDetails()

            assertEquals(2, restored.contents)
            assertEquals(opens, old.source.opens)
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
    fun `every choice about people comes back from an unencrypted backup`() {
        val old = PipelineHarness()
        old.catalog
            .userData(old.user)
            .people
            .makeEveryChoice(choiceFaces())
        val file =
            ByteArrayOutputStream().also {
                old.backup().write(it, BackupLevel.Data, "test", "test", encrypted = false) { _, _ -> }
            }

        val new = PipelineHarness()
        assertIs<LibraryBackup.Restored.Merged>(new.backup().restore(file.toByteArray().inputStream()))

        assertEquals(
            old.catalog
                .userData(old.user)
                .people
                .folded(),
            new.catalog
                .userData(new.user)
                .people
                .folded(),
        )
    }
}
