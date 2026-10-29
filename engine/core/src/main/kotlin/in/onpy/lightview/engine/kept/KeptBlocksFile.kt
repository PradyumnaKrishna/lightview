// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.kept

import `in`.onpy.lightview.engine.io.CRYPT_BLOCK_SIZE
import `in`.onpy.lightview.engine.source.SourceFile
import java.nio.ByteBuffer
import java.util.NavigableMap

/**
 * Reads a whole original with its kept 64 KiB blocks served locally and everything
 * else read from [original], so a master fetch does not download again the header
 * blocks metadata processing kept.
 *
 * Unlike [CachingSourceFile] it keeps nothing it reads: a master read covers most of
 * a file, which must not be held in memory or kept.
 *
 * @param kept the original's kept blocks, by block index; each whole, except the
 *   file's last block.
 */
class KeptBlocksFile(private val kept: NavigableMap<Long, ByteArray>, private val original: SourceFile) : SourceFile {
    override val size: Long get() = original.size

    override fun read(position: Long, dst: ByteBuffer): Int {
        if (position >= size) return -1
        val index = position / CRYPT_BLOCK_SIZE
        val offset = (position - index * CRYPT_BLOCK_SIZE).toInt()
        kept[index]?.let { block ->
            val n = minOf(dst.remaining(), block.size - offset)
            dst.put(block, offset, n)
            return n
        }
        // Read from the original only up to the next kept block, so it is served locally.
        val nextKept = kept.higherKey(index)?.let { it * CRYPT_BLOCK_SIZE } ?: size
        if (nextKept - position >= dst.remaining()) return original.read(position, dst)
        val upToKept = dst.slice().limit((nextKept - position).toInt())
        return original.read(position, upToKept).also { if (it > 0) dst.position(dst.position() + it) }
    }

    override fun close() = original.close()
}
