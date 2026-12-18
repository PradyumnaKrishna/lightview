// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.media.tags
import com.drew.lang.BufferBoundsException
import com.drew.lang.RandomAccessReader
import `in`.onpy.lightview.engine.source.CRYPT_BLOCK_SIZE
import `in`.onpy.lightview.engine.source.ReadAllowance
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.SourceFile
import `in`.onpy.lightview.engine.source.readUpTo
import java.io.IOException

/**
 * For TIFF-family files, whose directories can sit anywhere: metadata-extractor's stream reader
 * reaches an offset by reading everything before it, which can cost the whole file.
 */
internal class SeekingReader(private val file: SourceFile, private val allowance: ReadAllowance) :
    RandomAccessReader() {
    var sourceFailure: SourceException? = null
        private set

    private var windowStart = -1L
    private var window = ByteArray(0)

    override fun toUnshiftedOffset(localOffset: Int) = localOffset

    override fun getLength() = file.size

    override fun isValidIndex(index: Int, bytesRequested: Int) =
        index >= 0 && bytesRequested >= 0 && index.toLong() + bytesRequested - 1 < file.size

    override fun validateIndex(index: Int, bytesRequested: Int) {
        if (!isValidIndex(index, bytesRequested)) throw BufferBoundsException(index, bytesRequested, file.size)
    }

    override fun getByte(index: Int): Byte {
        validateIndex(index, 1)
        return windowAt(index.toLong())[(index - windowStart).toInt()]
    }

    override fun getBytes(index: Int, count: Int): ByteArray {
        validateIndex(index, count)
        if (count > CRYPT_BLOCK_SIZE) return read(index.toLong(), count)
        val held = windowAt(index.toLong())
        val from = (index - windowStart).toInt()
        return if (from + count <= held.size) held.copyOfRange(from, from + count) else read(index.toLong(), count)
    }

    private fun windowAt(position: Long): ByteArray {
        if (position < windowStart || position >= windowStart + window.size) {
            val start = position / CRYPT_BLOCK_SIZE * CRYPT_BLOCK_SIZE
            window = read(start, minOf(CRYPT_BLOCK_SIZE.toLong(), file.size - start).toInt())
            windowStart = start
        }
        return window
    }

    private val charged = HashSet<Long>()

    private fun read(position: Long, count: Int): ByteArray {
        if (count == 0) return ByteArray(0)
        for (block in position / CRYPT_BLOCK_SIZE..(position + count - 1) / CRYPT_BLOCK_SIZE) {
            if (charged.add(block)) {
                allowance.take(minOf(CRYPT_BLOCK_SIZE.toLong(), file.size - block * CRYPT_BLOCK_SIZE).toInt())
            }
        }
        return try {
            file.readUpTo(position, count)
        } catch (e: SourceException) {
            sourceFailure = sourceFailure ?: e
            throw IOException(e.message, e)
        }
    }
}
