// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.io

import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.SourceFile
import java.nio.ByteBuffer

/**
 * An original read in whole 64 KiB blocks, as rclone crypt stores it: a block costs about as much to fetch as part
 * of one. A miss fetches up to [MAX_RUN] missing blocks in one read, as range reads are not read ahead: block by
 * block, a video's 2 MB index would cost 32 requests to a rate-limited source. [fetched] holds every block when
 * [holdBytes] is null, else only the most recent within it. Thread-safe: a player may share one.
 */
class BlockFile(
    override val size: Long,
    private val kept: Map<Long, ByteArray> = emptyMap(),
    private val holdBytes: Int? = null,
    private val passLargeReads: Boolean = false,
    private val open: () -> SourceFile,
) : SourceFile {
    private var original: SourceFile? = null

    val fetched: MutableMap<Long, ByteArray> =
        if (holdBytes == null) {
            linkedMapOf()
        } else {
            object : LinkedHashMap<Long, ByteArray>(16, 0.75f, true) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>) =
                    size.toLong() * BLOCK > holdBytes
            }
        }

    @Synchronized
    override fun read(position: Long, dst: ByteBuffer): Int {
        if (position >= size) return -1
        val index = position / BLOCK
        val held = kept[index] ?: fetched[index]
        if (held == null && passLargeReads && dst.remaining() >= BLOCK) {
            // Straight through, stopping where a kept block can serve the rest locally.
            val nextKept =
                kept.keys
                    .filter { it > index }
                    .minOrNull()
                    ?.times(BLOCK) ?: size
            if (nextKept - position >= dst.remaining()) return opened().read(position, dst)
            val upToKept = dst.slice().limit((nextKept - position).toInt())
            return opened().read(position, upToKept).also { if (it > 0) dst.position(dst.position() + it) }
        }
        val block = held ?: fetch(index, last = (position + dst.remaining() - 1) / BLOCK)
        val offset = (position - index * BLOCK).toInt()
        val n = minOf(dst.remaining(), block.size - offset)
        if (n <= 0) return -1
        dst.put(block, offset, n)
        return n
    }

    @Synchronized
    fun block(index: Long): ByteArray = kept[index] ?: fetched[index] ?: fetch(index, last = index)

    private fun fetch(first: Long, last: Long): ByteArray {
        val end = minOf(last, first + MAX_RUN - 1, (size - 1) / BLOCK)
        var count = 1L
        while (first + count <= end && (first + count) !in kept && (first + count) !in fetched) count++
        val start = first * BLOCK
        val length = (minOf(size, (first + count) * BLOCK) - start).toInt()
        val run = opened().readUpTo(start, length)
        if (run.size < length) throw SourceException(SourceError.Changed, "Original shorter than its listed size")
        val blocks =
            (0 until count).map { i ->
                run.copyOfRange((i * BLOCK).toInt(), minOf(run.size, ((i + 1) * BLOCK).toInt()))
            }
        blocks.forEachIndexed { i, block -> fetched[first + i] = block }
        return blocks.first()
    }

    private fun opened(): SourceFile = original ?: open().also { original = it }

    @Synchronized
    override fun close() {
        original?.close()
    }

    companion object {
        const val BLOCK = CRYPT_BLOCK_SIZE

        const val MAX_RUN = 16L
    }
}
