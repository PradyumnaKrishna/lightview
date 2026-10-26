// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.io

import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.SourceFile
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer

/**
 * [skip] moves without reading, so a parser skipping image or video data fetches only the bytes it inspects.
 * Parsers often swallow I/O errors, so check [sourceFailure] before trusting their output.
 */
class SourceInputStream(private val file: SourceFile, private val allowance: ReadAllowance) : InputStream() {
    private var position = 0L

    var sourceFailure: SourceException? = null
        private set

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xff
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (position >= file.size) return -1
        val wanted = minOf(len.toLong(), file.size - position).toInt()
        allowance.take(wanted)
        val n =
            try {
                file.read(position, ByteBuffer.wrap(b, off, wanted))
            } catch (e: SourceException) {
                sourceFailure = sourceFailure ?: e
                throw IOException(e.message, e)
            }
        if (n > 0) position += n
        return n
    }

    override fun skip(n: Long): Long {
        if (n <= 0) return 0
        val skipped = minOf(n, file.size - position).coerceAtLeast(0)
        position += skipped
        return skipped
    }

    override fun available(): Int = 0
}

/** Bounds what an unusual file (a JPEG with megabytes of embedded XMP) costs a parse, across all its streams. */
class ReadAllowance(val maxBytes: Long) {
    var used = 0L
        private set

    var exhausted = false
        private set

    fun take(bytes: Int) {
        if (used + bytes > maxBytes) {
            exhausted = true
            throw ReadAllowanceSpent(maxBytes)
        }
        used += bytes
    }
}

class ReadAllowanceSpent(maxBytes: Long) : IOException("Needs more than $maxBytes bytes of headers")
