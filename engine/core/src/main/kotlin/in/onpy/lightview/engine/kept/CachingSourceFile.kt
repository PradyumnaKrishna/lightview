// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.kept

import `in`.onpy.lightview.engine.io.CRYPT_BLOCK_SIZE
import `in`.onpy.lightview.engine.io.readBlock
import `in`.onpy.lightview.engine.io.readUpTo
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.SourceFile
import java.nio.ByteBuffer

/**
 * Serves reads from previously kept 64 KiB blocks, fetching missing blocks from
 * [open] only when needed. rclone crypt decrypts in 64 KiB chunks, so whole
 * aligned blocks cost about the same to fetch as any part of one.
 *
 * A read spanning several missing blocks fetches them in one request, up to
 * [MAX_RUN_BLOCKS] at a time: range reads are not read ahead, so block by block a
 * video's 2 MB index would cost 32 requests to a rate-limited source.
 *
 * Newly fetched blocks are collected in [fetched]; the caller persists them only
 * after a successful parse, so a failed read never leaves partial data behind.
 *
 * [close] may come from another thread while a read blocks, to end a stalled read:
 * the read then fails, and nothing is opened after it.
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
    private var closed = false
    val fetched = linkedMapOf<Long, ByteArray>()

    override fun read(position: Long, dst: ByteBuffer): Int {
        if (position >= size) return -1
        val index = position / BLOCK_SIZE
        val block =
            cached[index] ?: fetched[index] ?: fetch(index, last = (position + dst.remaining() - 1) / BLOCK_SIZE)
        val offset = (position - index * BLOCK_SIZE).toInt()
        val n = minOf(dst.remaining(), block.size - offset)
        if (n <= 0) return -1
        dst.put(block, offset, n)
        return n
    }

    /** Block [index] whole, from kept or fetched blocks, fetching it when neither has it. */
    fun block(index: Long): ByteArray = cached[index] ?: fetched[index] ?: fetch(index, last = index)

    /**
     * Fetches block [first] and the missing blocks after it, up to [last] or the first
     * block already held, in one read, and returns block [first].
     *
     * @throws SourceException with [SourceError.Changed] when the file ends early.
     */
    private fun fetch(first: Long, last: Long): ByteArray {
        val file = opened()
        val end = minOf(last, first + MAX_RUN_BLOCKS - 1, (size - 1) / BLOCK_SIZE)
        var count = 1L
        while (first + count <= end && (first + count) !in cached && (first + count) !in fetched) count++
        if (count == 1L) return file.readBlock(first).also { fetched[first] = it }
        val start = first * BLOCK_SIZE
        val length = (minOf(size, (first + count) * BLOCK_SIZE) - start).toInt()
        val run = file.readUpTo(start, length)
        if (run.size < length) throw SourceException(SourceError.Changed, "Original shorter than its listed size")
        for (i in 0 until count) {
            val from = (i * BLOCK_SIZE).toInt()
            fetched[first + i] = run.copyOfRange(from, minOf(run.size, from + BLOCK_SIZE))
        }
        return fetched.getValue(first)
    }

    private fun opened(): SourceFile =
        synchronized(this) {
            if (closed) throw SourceException(SourceError.ReadFailed, "Closed")
            original ?: open().also { original = it }
        }

    override fun close() {
        synchronized(this) {
            closed = true
            original
        }?.close()
    }

    companion object {
        const val BLOCK_SIZE = CRYPT_BLOCK_SIZE

        /** Longest run of blocks one request fetches: 1 MiB. */
        const val MAX_RUN_BLOCKS = 16L
    }
}
