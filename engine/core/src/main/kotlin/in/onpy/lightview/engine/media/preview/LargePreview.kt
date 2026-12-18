// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.media.preview

import `in`.onpy.lightview.engine.library.previews.Previews
import `in`.onpy.lightview.engine.source.SourceFile
import `in`.onpy.lightview.engine.source.readUpTo
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The full-size JPEG many cameras embed, so a master needs only its byte range: in a TIFF-based
 * RAW, any IFD or SubIFD; in a JPEG, an MPF image typed as a large thumbnail (other MPF images,
 * such as Ultra HDR gain maps, are not previews). Malformed structure means no preview, never an exception.
 */
object LargePreview {
    /** Without its APP1 segments, so a decoder applies no orientation of its own: the photo's applies. */
    fun read(file: SourceFile, minLongEdge: Int = Previews.MASTER_LONG_EDGE): ByteArray? {
        val head = file.readUpTo(0, 8)
        val candidates =
            when {
                head.size < 8 -> emptyList()
                isJpeg(head) -> mpfPreviews(file)
                else -> tiffOrder(head)?.let { tiffPreviews(file, it) }.orEmpty()
            }
        return candidates
            .filter { it.offset >= 0 && it.length > 0 && it.offset + it.length <= file.size }
            .sortedByDescending { it.length }
            .firstNotNullOfOrNull { readIfLarge(file, it, minLongEdge) }
    }

    private class Range(val offset: Long, val length: Long)

    /** Reads the start first, so a small or lossless (raw data) JPEG costs one block. */
    private fun readIfLarge(file: SourceFile, range: Range, minLongEdge: Int): ByteArray? {
        if (range.length > Int.MAX_VALUE) return null
        val head = file.readUpTo(range.offset, minOf(range.length, HEAD_BYTES.toLong()).toInt())
        if (!isJpeg(head)) return null
        val dropped = mutableListOf<IntRange>()
        var position = 2
        while (true) {
            if (position + 4 > head.size || head.u8(position) != 0xFF) return null
            val marker = head.u8(position + 1)
            if (marker == 0xFF) {
                position++ // fill byte
                continue
            }
            val length = head.u16(position + 2, ByteOrder.BIG_ENDIAN)
            if (length < 2) return null
            when (marker) {
                in FRAME_MARKERS -> {
                    if (position + 9 > head.size) return null
                    val height = head.u16(position + 5, ByteOrder.BIG_ENDIAN)
                    val width = head.u16(position + 7, ByteOrder.BIG_ENDIAN)
                    if (maxOf(width, height) < minLongEdge) return null
                    break
                }

                // Any other frame type (lossless raw data, arithmetic coding), or image
                // data before any frame header: not a preview a decoder can use.
                in OTHER_FRAME_MARKERS, 0xDA -> {
                    return null
                }

                0xE1 -> {
                    dropped += position until position + 2 + length
                }
            }
            position += 2 + length
        }
        val rest = range.length.toInt() - head.size
        val jpeg = if (rest == 0) head else head + file.readUpTo(range.offset + head.size, rest)
        if (jpeg.size.toLong() != range.length) return null
        if (dropped.isEmpty()) return jpeg
        val out = ByteArrayOutputStream(jpeg.size)
        var from = 0
        for (segment in dropped) {
            out.write(jpeg, from, segment.first - from)
            from = segment.last + 1
        }
        out.write(jpeg, from, jpeg.size - from)
        return out.toByteArray()
    }

    private fun tiffPreviews(file: SourceFile, order: ByteOrder): List<Range> {
        val tiff = Tiff(file, 0, order)
        val found = mutableListOf<Range>()
        val pending = ArrayDeque<Long>()
        val seen = mutableSetOf<Long>()
        pending += tiff.u32(4) ?: return emptyList()
        while (pending.isNotEmpty() && seen.size < MAX_IFDS) {
            val ifd = pending.removeFirst()
            if (ifd == 0L || !seen.add(ifd)) continue
            val entries = tiff.ifd(ifd) ?: continue
            preview(entries)?.let(found::add)
            entries[TAG_SUB_IFDS]?.let { pending += tiff.values(it) }
            tiff.nextIfd(ifd)?.let(pending::add)
        }
        return found
    }

    private fun preview(entries: Map<Int, Tiff.Entry>): Range? {
        val pointer = entries[TAG_JPEG_OFFSET]?.inline
        val pointerLength = entries[TAG_JPEG_LENGTH]?.inline
        if (pointer != null && pointerLength != null) return Range(pointer, pointerLength)
        if (entries[TAG_COMPRESSION]?.inline !in JPEG_COMPRESSIONS) return null
        val strip = entries[TAG_STRIP_OFFSETS]?.takeIf { it.count == 1L }?.inline ?: return null
        val stripLength = entries[TAG_STRIP_BYTE_COUNTS]?.takeIf { it.count == 1L }?.inline ?: return null
        return Range(strip, stripLength)
    }

    private fun mpfPreviews(file: SourceFile): List<Range> {
        var position = 2L
        repeat(MAX_JPEG_SEGMENTS) {
            val header = file.readUpTo(position, 8)
            if (header.size < 8 || header.u8(0) != 0xFF) return emptyList()
            val marker = header.u8(1)
            val length = header.u16(2, ByteOrder.BIG_ENDIAN)
            if (marker == 0xDA || length < 2) return emptyList()
            if (marker == 0xE2 && header.copyOfRange(4, 8).contentEquals(MPF_ID)) {
                return mpfIndex(file, position + 8)
            }
            position += 2 + length
        }
        return emptyList()
    }

    /** MP Entry offsets are relative to the TIFF header at [start]. */
    private fun mpfIndex(file: SourceFile, start: Long): List<Range> {
        val order = tiffOrder(file.readUpTo(start, 8)) ?: return emptyList()
        val tiff = Tiff(file, start, order)
        val entries = tiff.ifd(tiff.u32(4) ?: return emptyList()) ?: return emptyList()
        val list = entries[TAG_MP_ENTRY] ?: return emptyList()
        if (list.count > MAX_MP_ENTRIES * MP_ENTRY_SIZE) return emptyList()
        val bytes = tiff.bytes(list.valueOffset, list.count.toInt()) ?: return emptyList()
        val buffer = ByteBuffer.wrap(bytes).order(order)
        return (0 until bytes.size / MP_ENTRY_SIZE).mapNotNull { i ->
            val attribute = buffer.getInt(i * MP_ENTRY_SIZE).toLong() and 0xFFFFFFFFL
            val size = buffer.getInt(i * MP_ENTRY_SIZE + 4).toLong() and 0xFFFFFFFFL
            val offset = buffer.getInt(i * MP_ENTRY_SIZE + 8).toLong() and 0xFFFFFFFFL
            // Offset 0 is the primary image, the photo itself.
            if (offset == 0L || attribute and MP_CLASS_MASK != MP_LARGE_THUMBNAIL) {
                null
            } else {
                Range(start + offset, size)
            }
        }
    }

    /** Byte order of a TIFF header (including ORF's and RW2's variant magic numbers); null if not one. */
    private fun tiffOrder(header: ByteArray): ByteOrder? {
        if (header.size < 8) return null
        val order =
            when {
                header.u8(0) == 0x49 && header.u8(1) == 0x49 -> ByteOrder.LITTLE_ENDIAN
                header.u8(0) == 0x4D && header.u8(1) == 0x4D -> ByteOrder.BIG_ENDIAN
                else -> return null
            }
        return order.takeIf { header.u16(2, order) in TIFF_MAGIC }
    }

    private class Tiff(private val file: SourceFile, private val start: Long, private val order: ByteOrder) {
        /** @property inline the value of a single SHORT or LONG, else null. */
        class Entry(val type: Int, val count: Long, val inline: Long?, val valueOffset: Long)

        fun bytes(offset: Long, length: Int): ByteArray? =
            file.readUpTo(start + offset, length).takeIf { it.size == length }

        fun u32(offset: Long): Long? =
            bytes(offset, 4)?.let {
                ByteBuffer
                    .wrap(it)
                    .order(order)
                    .int
                    .toLong() and
                    0xFFFFFFFFL
            }

        fun ifd(offset: Long): Map<Int, Entry>? {
            val count = bytes(offset, 2)?.u16(0, order) ?: return null
            if (count == 0 || count > MAX_IFD_ENTRIES) return null
            val raw = bytes(offset + 2, count * 12) ?: return null
            val buffer = ByteBuffer.wrap(raw).order(order)
            return (0 until count).associate { i ->
                val at = i * 12
                val type = buffer.getShort(at + 2).toInt() and 0xFFFF
                val values = buffer.getInt(at + 4).toLong() and 0xFFFFFFFFL
                val inline =
                    when {
                        values != 1L -> null
                        type == TYPE_SHORT -> buffer.getShort(at + 8).toLong() and 0xFFFF
                        type == TYPE_LONG || type == TYPE_IFD -> buffer.getInt(at + 8).toLong() and 0xFFFFFFFFL
                        else -> null
                    }
                (buffer.getShort(at).toInt() and 0xFFFF) to
                    Entry(type, values, inline, buffer.getInt(at + 8).toLong() and 0xFFFFFFFFL)
            }
        }

        fun nextIfd(offset: Long): Long? {
            val count = bytes(offset, 2)?.u16(0, order) ?: return null
            return u32(offset + 2 + count * 12L)
        }

        fun values(entry: Entry): List<Long> {
            if (entry.type != TYPE_LONG && entry.type != TYPE_IFD) return emptyList()
            entry.inline?.let { return listOf(it) }
            val count = minOf(entry.count, MAX_IFDS.toLong()).toInt()
            val raw = bytes(entry.valueOffset, count * 4) ?: return emptyList()
            val buffer = ByteBuffer.wrap(raw).order(order)
            return (0 until count).map { buffer.getInt(it * 4).toLong() and 0xFFFFFFFFL }
        }
    }

    private fun isJpeg(bytes: ByteArray) = bytes.size >= 2 && bytes.u8(0) == 0xFF && bytes.u8(1) == 0xD8

    private fun ByteArray.u8(at: Int) = this[at].toInt() and 0xFF

    private fun ByteArray.u16(at: Int, order: ByteOrder) =
        ByteBuffer
            .wrap(this, at, 2)
            .order(order)
            .short
            .toInt() and 0xFFFF

    /** Enough of a preview's start to hold its frame header after any EXIF and MPF segments. */
    private const val HEAD_BYTES = 64 * 1024

    /** SOF0–SOF2: baseline, extended and progressive Huffman JPEG, which platform decoders read. */
    private val FRAME_MARKERS = 0xC0..0xC2

    /** Lossless (raw sensor data in CR2 and DNG), hierarchical and arithmetic-coded frames. */
    private val OTHER_FRAME_MARKERS = setOf(0xC3, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF)

    private const val TAG_COMPRESSION = 0x0103
    private const val TAG_STRIP_OFFSETS = 0x0111
    private const val TAG_STRIP_BYTE_COUNTS = 0x0117
    private const val TAG_SUB_IFDS = 0x014A
    private const val TAG_JPEG_OFFSET = 0x0201
    private const val TAG_JPEG_LENGTH = 0x0202
    private const val TAG_MP_ENTRY = 0xB002

    private val JPEG_COMPRESSIONS = setOf(6L, 7L)

    /** TIFF's 42, Olympus ORF's "RO" and "SR", Panasonic RW2's 0x55. */
    private val TIFF_MAGIC = setOf(42, 0x4F52, 0x5352, 0x55)

    private const val TYPE_SHORT = 3
    private const val TYPE_LONG = 4
    private const val TYPE_IFD = 13

    private val MPF_ID = "MPF\u0000".toByteArray(Charsets.US_ASCII)
    private const val MP_ENTRY_SIZE = 16

    /** MP type code (the attribute's low 24 bits) 0x0100xx: large thumbnails (VGA 0x010001, full HD 0x010002, larger). */
    private const val MP_CLASS_MASK = 0x00FFFF00L
    private const val MP_LARGE_THUMBNAIL = 0x00010000L

    private const val MAX_IFDS = 16
    private const val MAX_IFD_ENTRIES = 1_000
    private const val MAX_JPEG_SEGMENTS = 32
    private const val MAX_MP_ENTRIES = 16
}
