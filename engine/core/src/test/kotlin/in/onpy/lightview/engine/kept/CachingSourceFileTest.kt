// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.kept

import `in`.onpy.lightview.engine.source.SourceFile
import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class CachingSourceFileTest {
    private val block = CachingSourceFile.BLOCK_SIZE

    /** A file of [blocks] blocks that counts the reads it serves, each one request to a range-reading source. */
    private class CountingFile(blocks: Int) : SourceFile {
        val bytes = ByteArray(blocks * CachingSourceFile.BLOCK_SIZE) { (it % 251).toByte() }
        var reads = 0
        override val size = bytes.size.toLong()

        override fun read(position: Long, dst: ByteBuffer): Int {
            reads++
            val n = minOf(dst.remaining().toLong(), size - position).toInt()
            dst.put(bytes, position.toInt(), n)
            return n
        }

        override fun close() = Unit
    }

    // A video's index spans many blocks; a request per block would add up against Drive's rate limits.
    @Test
    fun `a read across missing blocks fetches them in one request, around kept ones`() {
        val original = CountingFile(blocks = 8)
        // Block 5 is kept: the run stops before it, and it is not downloaded again.
        val file =
            CachingSourceFile(original.size, mapOf(5L to original.bytes.copyOfRange(5 * block, 6 * block))) { original }

        val read = ByteArray(7 * block)
        val buffer = ByteBuffer.wrap(read)
        while (buffer.hasRemaining()) file.read(block.toLong() + buffer.position(), buffer)

        assertContentEquals(original.bytes.copyOfRange(block, 8 * block), read)
        assertEquals(2, original.reads) // blocks 1–4, then 6–7
        assertEquals(setOf(1L, 2L, 3L, 4L, 6L, 7L), file.fetched.keys)
    }
}
