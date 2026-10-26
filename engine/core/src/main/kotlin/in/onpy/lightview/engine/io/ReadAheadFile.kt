// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.io

import `in`.onpy.lightview.engine.source.SourceFile
import java.nio.ByteBuffer

/**
 * Serves reads from whole 64 KiB blocks held in a small LRU, in memory only.
 *
 * Players and decoders read through file descriptors in small, often repeated
 * requests, and a player reopens its file on every seek. Whole crypt-aligned blocks
 * cost about the same to fetch as part of one, so keeping the last few makes repeated
 * and nearby reads free. Nothing here is persisted: full originals are never kept.
 *
 * Thread-safe; one instance may be shared by several open descriptors. Fetches are
 * serialised, which also keeps a metered source's counter consistent.
 *
 * @param capacityBytes memory bound for cached blocks.
 */
class ReadAheadFile(private val file: SourceFile, capacityBytes: Int = 16 shl 20) : SourceFile {
    override val size: Long get() = file.size

    private val capacity = maxOf(1, capacityBytes / BLOCK)
    private val blocks =
        object : LinkedHashMap<Long, ByteArray>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>) = size > capacity
        }

    @Synchronized
    override fun read(position: Long, dst: ByteBuffer): Int {
        if (position >= size) return -1
        val index = position / BLOCK
        val block = blocks[index] ?: fetch(index)
        val offset = (position - index * BLOCK).toInt()
        val n = minOf(dst.remaining(), block.size - offset)
        if (n <= 0) return -1
        dst.put(block, offset, n)
        return n
    }

    private fun fetch(index: Long): ByteArray = file.readBlock(index).also { blocks[index] = it }

    override fun close() = file.close()

    private companion object {
        const val BLOCK = CRYPT_BLOCK_SIZE
    }
}
