// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.kept

import `in`.onpy.lightview.engine.io.CRYPT_BLOCK_SIZE
import `in`.onpy.lightview.engine.io.readBlock
import `in`.onpy.lightview.engine.source.SourceFile
import java.nio.ByteBuffer

/**
 * Serves reads from previously kept 64 KiB blocks, fetching missing blocks from
 * [open] only when needed. rclone crypt decrypts in 64 KiB chunks, so whole
 * aligned blocks cost about the same to fetch as any part of one.
 *
 * Newly fetched blocks are collected in [fetched]; the caller persists them only
 * after a successful parse, so a failed read never leaves partial data behind.
 *
 * @param cached blocks already kept for this content, by block index.
 * @param open opens the original; called at most once, on the first miss.
 */
class CachingSourceFile(
    override val size: Long,
    private val cached: Map<Long, ByteArray>,
    private val open: () -> SourceFile,
) : SourceFile {
    private var original: SourceFile? = null
    val fetched = linkedMapOf<Long, ByteArray>()

    override fun read(position: Long, dst: ByteBuffer): Int {
        if (position >= size) return -1
        val index = position / BLOCK_SIZE
        val block = cached[index] ?: fetched[index] ?: fetch(index)
        val offset = (position - index * BLOCK_SIZE).toInt()
        val n = minOf(dst.remaining(), block.size - offset)
        if (n <= 0) return -1
        dst.put(block, offset, n)
        return n
    }

    /** Block [index] whole, from kept or fetched blocks, fetching it when neither has it. */
    fun block(index: Long): ByteArray = cached[index] ?: fetched[index] ?: fetch(index)

    private fun fetch(index: Long): ByteArray {
        val file = original ?: open().also { original = it }
        return file.readBlock(index).also { fetched[index] = it }
    }

    override fun close() {
        original?.close()
    }

    companion object {
        const val BLOCK_SIZE = CRYPT_BLOCK_SIZE
    }
}
