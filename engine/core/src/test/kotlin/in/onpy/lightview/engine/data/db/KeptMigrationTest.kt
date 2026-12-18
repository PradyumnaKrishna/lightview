// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.data.db
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import `in`.onpy.lightview.engine.data.identity.Fingerprint
import `in`.onpy.lightview.engine.data.kept.KeptStore
import `in`.onpy.lightview.engine.media.preview.EmbeddedPreview
import `in`.onpy.lightview.engine.media.tags.RawTags
import `in`.onpy.lightview.engine.source.CRYPT_BLOCK_SIZE
import java.io.File
import java.nio.file.Files
import java.sql.DriverManager
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class KeptMigrationTest {
    private val folder = Files.createTempDirectory("kept").toFile()
    private val file = File(folder, "kept.db")
    private val a = Fingerprint("a".repeat(64))

    @AfterTest
    fun cleanUp() {
        folder.deleteRecursively()
    }

    /** A kept store as 0.7.0 left it: header blocks beside each dump. */
    private fun keptFrom07(
        blocks: Int,
        tags: ByteArray = RawTags(emptyMap()).encode(),
        made: Boolean = true,
        block: (Int) -> ByteArray = { Random.nextBytes(CRYPT_BLOCK_SIZE) },
    ) {
        File("src/main/sqldelight-kept/databases/1.db").copyTo(file)
        DriverManager.getConnection("jdbc:sqlite:${file.path}").use { c ->
            c.createStatement().use {
                it.execute("PRAGMA user_version = ${SquashedSchema.KEPT_SQUASHED + 1}")
                it.execute("INSERT INTO content VALUES ('k', '${a.hex}')")
                if (made) it.execute("INSERT INTO master VALUES ('k', 1, 10, 10, 100, 2000, 1, NULL, 1)")
            }
            c.prepareStatement("INSERT INTO tag_dump VALUES ('k', 5, ?, 65536, NULL)").use {
                it.setBytes(1, tags)
                it.executeUpdate()
            }
            c.prepareStatement("INSERT INTO block VALUES ('k', ?, ?)").use { insert ->
                repeat(blocks) {
                    insert.setInt(1, it)
                    insert.setBytes(2, block(it))
                    insert.executeUpdate()
                }
            }
        }
    }

    private fun open(): KeptStore = openKept(JdbcSqliteDriver("jdbc:sqlite:${file.path}"))

    @Test
    fun `a kept store from 0_7 keeps its dumps and records, and compacting takes its header blocks`() {
        keptFrom07(blocks = 2)

        val kept = open()
        kept.compact()

        assertNotNull(kept.dump("k"))
        assertNotNull(kept.master("k"))
        assertEquals(a, kept.fingerprint("k"))
        val blocksLeft =
            DriverManager.getConnection("jdbc:sqlite:${file.path}").use { c ->
                c.createStatement().executeQuery("SELECT 1 FROM block").next()
            }
        assertFalse(blocksLeft)
    }

    @Test
    fun `compacting gives back the space the header blocks took`() {
        keptFrom07(blocks = 300)
        val kept = open()
        val before = file.length()

        assertTrue(kept.wantsCompacting())
        kept.compact()

        assertFalse(kept.wantsCompacting())
        assertTrue(file.length() < before / 10, "${file.length()} bytes of $before")
    }

    @Test
    fun `compacting keeps the embedded thumbnail of content with no preview yet`() {
        val offset = CRYPT_BLOCK_SIZE - 10
        val tags =
            RawTags(
                mapOf(EmbeddedPreview.JPEG_OFFSET_TAG to "$offset", "Exif Thumbnail/Thumbnail Length" to "30"),
            ).encode()
        keptFrom07(
            blocks = 2,
            tags = tags,
            made = false,
        ) { index -> ByteArray(CRYPT_BLOCK_SIZE) { (index + 1).toByte() } }

        val kept = open()
        kept.compact()

        assertContentEquals(ByteArray(10) { 1 } + ByteArray(20) { 2 }, kept.embedded("k"))
    }
}
