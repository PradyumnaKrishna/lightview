// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source
import `in`.onpy.lightview.engine.common.EngineInternal
import `in`.onpy.lightview.engine.source.SourceFile
import java.nio.ByteBuffer

/**
 * The unit of the kept store's blocks and of a fingerprint's first block, so it never changes. rclone crypt
 * encrypts in independent chunks of this size, so a whole block costs about as much to fetch as part of one.
 */
const val CRYPT_BLOCK_SIZE = 65536

fun SourceFile.counting(onRead: (Int) -> Unit): SourceFile {
    val file = this
    return object : SourceFile by file {
        override fun read(position: Long, dst: ByteBuffer): Int =
            file.read(position, dst).also { if (it > 0) onRead(it) }
    }
}

/** Fewer than [length] bytes only at the end of the file. */
@EngineInternal
fun SourceFile.readUpTo(position: Long, length: Int): ByteArray {
    val buffer = ByteBuffer.allocate(length)
    while (buffer.hasRemaining() && read(position + buffer.position(), buffer) > 0) Unit
    return if (buffer.hasRemaining()) buffer.array().copyOf(buffer.position()) else buffer.array()
}
