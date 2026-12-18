// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.SourceFile
import `in`.onpy.lightview.engine.source.crypt.ContentCipher
import java.nio.ByteBuffer

/** rclone crypt encrypts in independent 64 KiB chunks, so a whole block costs about as much to fetch as part of one. */
const val CRYPT_BLOCK_SIZE = ContentCipher.BLOCK

internal fun SourceFile.counting(onRead: (Int) -> Unit): SourceFile {
    val file = this
    return object : SourceFile by file {
        override fun read(position: Long, dst: ByteBuffer): Int =
            file.read(position, dst).also {
                if (it >
                    0
                ) {
                    onRead(it)
                }
            }
    }
}

/** Fewer than [length] bytes only at the end of the file. */
internal fun SourceFile.readUpTo(position: Long, length: Int): ByteArray {
    val buffer = ByteBuffer.allocate(length)
    while (buffer.hasRemaining() && read(position + buffer.position(), buffer) > 0) Unit
    return if (buffer.hasRemaining()) buffer.array().copyOf(buffer.position()) else buffer.array()
}

/** @throws SourceException [SourceError.Changed] when the file ends before its listed size. */
internal fun SourceFile.readBlock(index: Long): ByteArray {
    val start = index * CRYPT_BLOCK_SIZE
    val length = minOf(CRYPT_BLOCK_SIZE.toLong(), size - start).toInt()
    val block = readUpTo(start, length)
    if (block.size < length) throw SourceException(SourceError.Changed, "Original shorter than its listed size")
    return block
}
