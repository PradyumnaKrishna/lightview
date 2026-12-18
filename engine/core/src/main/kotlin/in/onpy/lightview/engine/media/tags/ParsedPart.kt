// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.media.tags
import `in`.onpy.lightview.engine.source.ReadAllowance
import `in`.onpy.lightview.engine.source.SourceFile
import `in`.onpy.lightview.engine.source.SourceInputStream
import `in`.onpy.lightview.engine.source.readUpTo
import java.nio.ByteBuffer

/**
 * The part of a file the parsers need. Walking what lies past it would fetch every crypt block of
 * it, as its pieces are smaller than a block: a PNG's image chunks, a GIF's frames, a JPEG's
 * extended XMP (depth maps, panorama sources, megabytes) and a fragmented video's fragments.
 * Metadata written after the image data of a PNG or GIF is not read.
 *
 * @throws in.onpy.lightview.engine.source.SourceException when the source fails while walking.
 */
internal object ParsedPart {
    fun of(file: SourceFile, allowance: ReadAllowance): SourceFile {
        val start = file.readUpTo(0, 8)
        return when {
            start.startsWith(PNG) -> png(file)
            start.startsWith(GIF) -> gif(file)
            start.startsWith(JPEG) -> jpeg(file)
            else -> iso(file, allowance)
        } ?: file
    }

    private fun iso(file: SourceFile, allowance: ReadAllowance): SourceFile? {
        val stream = SourceInputStream(file, allowance)
        val end = stream.use { IsoBoxes.headersEnd(it, file.size) }
        stream.sourceFailure?.let { throw it }
        return if (end < file.size) Spliced(file, listOf(0L until end)) else null
    }

    private fun png(file: SourceFile): SourceFile? {
        var position = PNG.size.toLong()
        repeat(MAX_STEPS) {
            val header = file.readUpTo(position, 8)
            if (header.size < 8) return null
            when (String(header, 4, 4, Charsets.ISO_8859_1)) {
                "IDAT" -> return Spliced(file, listOf(0L until position), PNG_END)
                "IEND" -> return null
            }
            position += 12 + header.u32(0)
        }
        return null
    }

    private fun gif(file: SourceFile): SourceFile? {
        fun byteAt(position: Long): Int? =
            file
                .readUpTo(position, 1)
                .firstOrNull()
                ?.toInt()
                ?.and(0xff)

        val screen = byteAt(10) ?: return null
        var position = 13L + if (screen and 0x80 != 0) 3L shl ((screen and 7) + 1) else 0
        var steps = 0
        while (steps++ < MAX_STEPS) {
            when (byteAt(position)) {
                0x2C -> return Spliced(file, listOf(0L until position), byteArrayOf(0x3B))
                0x21 -> position += 2
                else -> return null
            }
            // An extension's sub-blocks, up to the empty one that ends them.
            do {
                val length = byteAt(position) ?: return null
                position += 1 + length
            } while (length != 0 && steps++ < MAX_STEPS)
        }
        return null
    }

    /**
     * Extended XMP runs are cut only where the run's last segment is found where equal-sized
     * chunks put it, so finding the end reads two segment headers instead of every one.
     */
    private fun jpeg(file: SourceFile): SourceFile? {
        val kept = mutableListOf<LongRange>()
        var from = 0L
        var position = 2L
        var steps = 0
        while (steps++ < MAX_STEPS) {
            val header = file.readUpTo(position, 4)
            if (header.size < 4 || header[0] != 0xFF.toByte()) break
            val marker = header[1].toInt() and 0xff
            if (marker == SOS || marker == EOI) break
            val length = header.u16(2)
            val end = extendedRunEnd(file, position, length)
            if (end != null) {
                kept += from until position
                from = end
            }
            position = end ?: (position + 2 + length)
        }
        if (kept.isEmpty()) return null
        kept += listOf(from until file.size)
        return Spliced(file, kept)
    }

    private fun extendedRunEnd(file: SourceFile, position: Long, length: Int): Long? {
        val first = extendedSegment(file, position) ?: return null
        if (first.offset != 0L || length <= EXTENSION_HEADER) return null
        val chunk = length - EXTENSION_HEADER
        val count = (first.total + chunk - 1) / chunk
        val lastAt = position + (count - 1) * (length + 2)
        val last = extendedSegment(file, lastAt) ?: return null
        val lastChunk = first.total - (count - 1) * chunk
        val consistent =
            last.guid == first.guid &&
                last.offset == (count - 1) * chunk &&
                (last.length - EXTENSION_HEADER).toLong() == lastChunk
        return if (consistent) lastAt + 2 + last.length else null
    }

    private class Extended(val length: Int, val guid: String, val total: Long, val offset: Long)

    private fun extendedSegment(file: SourceFile, position: Long): Extended? {
        val header = file.readUpTo(position, 4 + EXTENSION_HEADER - 2)
        if (header.size < 4 + EXTENSION_HEADER - 2 || header[0] != 0xFF.toByte() || header[1] != 0xE1.toByte()) {
            return null
        }
        if (!header.copyOfRange(4, 4 + XMP_EXTENSION.size).contentEquals(XMP_EXTENSION)) return null
        val guid = String(header, 4 + XMP_EXTENSION.size, 32, Charsets.ISO_8859_1)
        val numbers = 4 + XMP_EXTENSION.size + 32
        return Extended(header.u16(2), guid, header.u32(numbers), header.u32(numbers + 4))
    }

    /** [pieces] of the file in order, then [tail]. */
    private class Spliced(
        private val file: SourceFile,
        private val pieces: List<LongRange>,
        private val tail: ByteArray = ByteArray(0),
    ) : SourceFile by file {
        override val size: Long = pieces.sumOf { it.last - it.first + 1 } + tail.size

        override fun read(position: Long, dst: ByteBuffer): Int {
            var skipped = 0L
            for (piece in pieces) {
                val length = piece.last - piece.first + 1
                if (position < skipped + length) {
                    val room = minOf(dst.remaining().toLong(), skipped + length - position).toInt()
                    return file
                        .read(
                            piece.first + position - skipped,
                            dst.duplicate().limit(dst.position() + room),
                        ).also {
                            if (it > 0) dst.position(dst.position() + it)
                        }
                }
                skipped += length
            }
            val at = (position - skipped).toInt()
            if (at >= tail.size) return -1
            val n = minOf(dst.remaining(), tail.size - at)
            dst.put(tail, at, n)
            return n
        }
    }

    private fun ByteArray.startsWith(prefix: ByteArray) =
        size >= prefix.size && copyOf(prefix.size).contentEquals(prefix)

    private fun ByteArray.u16(at: Int) = ((this[at].toInt() and 0xff) shl 8) or (this[at + 1].toInt() and 0xff)

    private fun ByteArray.u32(at: Int) = (u16(at).toLong() shl 16) or u16(at + 2).toLong()

    private const val MAX_STEPS = 4096
    private const val SOS = 0xDA
    private const val EOI = 0xD9

    private val PNG = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private val PNG_END = byteArrayOf(0, 0, 0, 0, 0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(), 0x42, 0x60, 0x82.toByte())
    private val GIF = "GIF8".toByteArray(Charsets.ISO_8859_1)
    private val JPEG = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())
    private val XMP_EXTENSION = "http://ns.adobe.com/xmp/extension/\u0000".toByteArray(Charsets.ISO_8859_1)

    /** Length field, namespace, GUID, full length and offset: what precedes an extended chunk. */
    private val EXTENSION_HEADER = 2 + XMP_EXTENSION.size + 32 + 4 + 4
}
