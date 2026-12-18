// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.media.tags
import `in`.onpy.lightview.engine.source.BlockFile
import `in`.onpy.lightview.engine.source.CRYPT_BLOCK_SIZE
import `in`.onpy.lightview.engine.source.InMemoryFile
import `in`.onpy.lightview.engine.source.LocalFolderSource
import `in`.onpy.lightview.engine.source.SourceFile
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class TagReaderTest {
    private fun tiffWithDirectoryAtEnd(size: Int): ByteArray {
        val tags = intArrayOf(0x010E, 0x010F, 0x0110, 0x0131, 0x013B, 0x8298)
        val entries = 60
        val directory = size - (2 + 12 * entries + 4)
        val tiff = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        tiff.put("II".toByteArray()).putShort(42).putInt(directory)
        tiff.position(100).put("abcdefg\u0000".toByteArray())
        tiff.position(directory).putShort(entries.toShort())
        repeat(entries) {
            tiff
                .putShort(tags[it % tags.size].toShort())
                .putShort(2)
                .putInt(8)
                .putInt(100)
        }
        return tiff.array()
    }

    @Test
    fun `a TIFF with its directory far from its values is read within a small allowance`() {
        val bytes = tiffWithDirectoryAtEnd(2 * 1024 * 1024)
        val file =
            object : SourceFile {
                override val size = bytes.size.toLong()

                override fun read(position: Long, dst: ByteBuffer): Int {
                    val n = minOf(dst.remaining().toLong(), size - position).toInt()
                    dst.put(bytes, position.toInt(), n)
                    return n
                }

                override fun close() = Unit
            }

        val result = TagReader.read(file, maxReadBytes = 1024 * 1024)

        assertIs<TagReadResult.Read>(result)
    }

    @Test
    fun `a fragmented video is read up to its first fragment, not through them all`() {
        val bytes = testMp4(Instant.parse("2024-02-03T04:05:06Z"), mediaBytes = 20_000, fragments = 300)
        var fetched = 0L
        val file =
            object : SourceFile {
                override val size = bytes.size.toLong()

                override fun read(position: Long, dst: ByteBuffer): Int {
                    val n = minOf(dst.remaining().toLong(), size - position).toInt()
                    dst.put(bytes, position.toInt(), n)
                    fetched += n
                    return n
                }

                override fun close() = Unit
            }

        TagReader.read(BlockFile(file.size) { file })

        assertTrue(fetched <= CRYPT_BLOCK_SIZE, "fetched $fetched bytes")
    }

    @Test
    fun `image data in pieces smaller than a block is not walked through`() {
        val folder = File(System.getProperty("lightview.fixtures") ?: ".cache/fixtures", "generated/misc")
        assumeTrue(folder.resolve("noise.png").isFile, "fixtures not built; run tools/fixtures/build.sh")
        for (name in listOf("depth-map.jpg", "noise.png", "long-animation.gif")) {
            val file = LocalFolderSource(folder.toPath()).open(name)
            val blocks = BlockFile(file.size) { file }

            assertIs<TagReadResult.Read>(TagReader.read(blocks))

            assertTrue(blocks.fetched.size <= 2, "$name fetched ${blocks.fetched.size} blocks")
        }
    }

    @Test
    fun `a JPEG's EXIF thumbnail is read as its exact bytes`() {
        // Random, so a read at any other offset differs.
        val thumbnail = Random(1).nextBytes(3_000)

        val read = TagReader.read(InMemoryFile(testJpeg("2025:07:14 18:32:10", thumbnail = thumbnail)))

        assertContentEquals(thumbnail, assertIs<TagReadResult.Read>(read).embedded)
    }

    @Test
    fun `XMP in a box after the moov is read`() {
        val xmp =
            """<x:xmpmeta xmlns:x="adobe:ns:meta/">""" +
                """<rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">""" +
                """<rdf:Description rdf:about="" xmlns:xmp="http://ns.adobe.com/xap/1.0/" xmp:Rating="4"/>""" +
                "</rdf:RDF></x:xmpmeta>"
        val bytes = testMp4(Instant.parse("2024-02-03T04:05:06Z"), mediaBytes = 1000, xmp = xmp)

        val read = assertIs<TagReadResult.Read>(TagReader.read(InMemoryFile(bytes)))

        assertEquals("4", read.tags.values["XMP/xmp:Rating"])
    }
}
