// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup.file
import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.backup.keys.BackupKey
import `in`.onpy.lightview.engine.backup.keys.Passphrase
import `in`.onpy.lightview.engine.backup.sync.fakeDerive
import `in`.onpy.lightview.engine.data.choices.ChoiceLog
import `in`.onpy.lightview.engine.data.choices.FolderAccess
import `in`.onpy.lightview.engine.data.choices.Mark
import `in`.onpy.lightview.engine.data.choices.logOldAlbum
import `in`.onpy.lightview.engine.data.choices.markSnapshot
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

class BackupRoundTripTest {
    private fun PipelineHarness.keptCount() = kept.contents.all().size

    private fun PipelineHarness.write(level: BackupLevel, key: BackupKey? = null): ByteArray {
        val out = ByteArrayOutputStream()
        backupWriter().write(out, level, "test", "test", key) { _, _ -> }
        return out.toByteArray()
    }

    private fun PipelineHarness.restore(file: ByteArray) =
        assertIs<BackupFile.Restored.Merged>(backupMerger().restore(file.inputStream()))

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
            old.choices.marks.mark(setOf(a), Mark.Favorite, on = true)
            val file = old.write(BackupLevel.Complete)

            val new = PipelineHarness(source = old.source)
            new.restore(file)
            new.list()
            val opens = old.source.opens
            new.readDetails()
            new.fetchPreviews()
            new.deriveThumbnails()

            assertEquals(opens, old.source.opens)
            assertEquals(setOf(a), new.choices.marks.marked(setOf(a), Mark.Favorite))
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
            old.choices.marks.mark(setOf(a), Mark.Favorite, on = true)
            old.choices.marks.mark(setOf(b), Mark.Hidden, on = true)
            old.user.logOldAlbum(a, at = 1)
            val file = asMadeBy051(old.write(BackupLevel.Details))

            val new = PipelineHarness(source = old.source)
            new.restore(file)

            assertEquals(old.user.markSnapshot(), new.user.markSnapshot())
            assertTrue(
                new.choices.log
                    .ops()
                    .none { it.field in ChoiceLog.RETIRED },
            )
            assertEquals(2, new.keptCount())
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
            old.choices.marks.mark(setOf(b), Mark.Favorite, on = true)
            val file = old.write(BackupLevel.Details)
            old.source.remove("b.jpg")

            val new = PipelineHarness(source = old.source)
            new.restore(file)
            new.list()
            new.readDetails()

            assertEquals(1, new.retention().dropUnmatched())
            assertEquals(1, new.keptCount())
            assertEquals(setOf(b), new.choices.marks.marked(setOf(b), Mark.Favorite))
        }

    @Test
    fun `an unwalked phone folder does not hold back dropping unmatched restored data`() =
        runTest {
            val old = PipelineHarness()
            old.indexed("a.jpg", "b.jpg")
            val file = old.write(BackupLevel.Details)
            old.source.remove("b.jpg")

            val new = PipelineHarness(source = old.source)
            new.catalog.db.librarySourceQueries
                .insert("phone", "", "phone", 1)
            new.restore(file)
            new.list()
            new.readDetails()

            assertEquals(1, new.retention().dropUnmatched())
            assertEquals(1, new.keptCount())
        }

    @Test
    fun `an unencrypted backup leaves out folders' accounts and crypt checks, an encrypted one keeps them`() {
        val phone = PipelineHarness()
        val check = "0123456789abcdef".repeat(2)
        phone.choices.folders.addFolder("drive-crypt", "root", "Library", FolderAccess("a@example.com", null, check))
        val text = { key: BackupKey? ->
            val written = phone.write(BackupLevel.Data, key).inputStream()
            val opened = key?.let { BackupCipher.open(written) { _, _ -> it } as BackupCipher.Opened.Open }
            ZipInputStream(opened?.stream ?: written).use { zip ->
                generateSequence { zip.nextEntry }.joinToString { String(zip.readBytes()) }
            }
        }

        val plain = text(null)
        val encrypted = text(fakeDerive(Passphrase.random(), ByteArray(16)))
        assertFalse(check in plain || "a@example.com" in plain)
        assertTrue(check in encrypted && "a@example.com" in encrypted)
    }

    @Test
    fun `every choice about people comes back from an unencrypted backup`() {
        val old = PipelineHarness()
        old.catalog
            .choices(old.user)
            .people
            .makeEveryChoice(choiceFaces())
        val file = old.write(BackupLevel.Data)

        val new = PipelineHarness()
        new.restore(file)

        assertEquals(
            old.catalog
                .choices(old.user)
                .people
                .folded(),
            new.catalog
                .choices(new.user)
                .people
                .folded(),
        )
    }
}
