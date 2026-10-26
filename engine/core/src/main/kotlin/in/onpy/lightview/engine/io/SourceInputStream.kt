// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.io

import `in`.onpy.lightview.engine.source.SourceFile
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer

/**
 * Sequential view of a [SourceFile] for parsers that expect an [InputStream].
 *
 * [skip] moves the position without reading, so a parser that skips over image or
 * video data (as metadata-extractor does with JPEG scans and MP4 `mdat` boxes)
 * only causes the bytes it actually inspects to be fetched. Reads stop at
 * [limit], which bounds what one malformed or unusual file can cost.
 *
 * Parsers often swallow I/O errors and return partial results, so the first
 * failure is kept in [failure]; callers must check it before trusting the output.
 */
class SourceInputStream(private val file: SourceFile, private val limit: Long = file.size) : InputStream() {
    private var position = 0L

    /** The first read error, if any. A non-null value means the parse saw truncated data. */
    var failure: IOException? = null
        private set

    private val end get() = minOf(limit, file.size)

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xff
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (position >= end) return -1
        val n =
            try {
                file.read(position, ByteBuffer.wrap(b, off, minOf(len.toLong(), end - position).toInt()))
            } catch (e: IOException) {
                failure = failure ?: e
                throw e
            } catch (e: Exception) {
                // Source failures (SourceException and runtime errors) surface as I/O failures.
                throw IOException(e.message, e).also { failure = failure ?: it }
            }
        if (n > 0) position += n
        return n
    }

    override fun skip(n: Long): Long {
        if (n <= 0) return 0
        val skipped = minOf(n, end - position).coerceAtLeast(0)
        position += skipped
        return skipped
    }

    override fun available(): Int = 0
}
