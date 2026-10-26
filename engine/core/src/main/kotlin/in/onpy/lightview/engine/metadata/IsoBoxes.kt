// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.metadata

import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream

/**
 * Reads the few ISO base media file format (MP4, MOV, HEIF) facts that
 * metadata-extractor does not expose but Immich relies on via ExifTool:
 *
 * - `ISOBMFF/Primary Width|Height`: size of a HEIF's primary image (`pitm` → `ipma` →
 *   `ispe`). The first `ispe` is often a grid tile, and EXIF sizes can be stale.
 * - `ISOBMFF/Track Width|Height`: the first visual track's size (`tkhd`).
 * - `ISOBMFF/ISO 6709`: the location Android and many cameras write in `moov/udta/©xyz`,
 *   or the 3GPP `loci` box some phones and ffmpeg use.
 *
 * Only box headers and these small boxes are read; media data is skipped.
 */
internal object IsoBoxes {
    /** Never throws: these facts supplement metadata-extractor's, and a bad box must not discard the rest. */
    fun read(stream: InputStream, length: Long): Map<String, String> {
        val reader = BoxReader(stream)
        val found = Found()
        try {
            if (looksLikeIsoBmff(reader)) reader.walk(length, found)
        } catch (_: Exception) {
            // Untrusted bytes: keep what was found up to the problem.
        }
        return found.toTags()
    }

    private fun looksLikeIsoBmff(reader: BoxReader): Boolean {
        val size = reader.u32()
        val type = reader.fourCc()
        reader.skipBytes(size - 8)
        return type == "ftyp"
    }

    private class Found {
        var primaryItem: Long? = null
        val properties = mutableListOf<Pair<Int, Int>?>() // ipco entries; ispe as (w, h), others null
        val associations = mutableMapOf<Long, List<Int>>() // item ID → 1-based ipco indexes
        var trackSize: Pair<Int, Int>? = null
        var location: String? = null

        fun toTags(): Map<String, String> {
            val tags = linkedMapOf<String, String>()
            val primary =
                primaryItem?.let { item ->
                    associations[item]?.firstNotNullOfOrNull { index -> properties.getOrNull(index - 1) }
                }
            primary?.let {
                tags["ISOBMFF/Primary Width"] = it.first.toString()
                tags["ISOBMFF/Primary Height"] = it.second.toString()
            }
            trackSize?.let {
                tags["ISOBMFF/Track Width"] = it.first.toString()
                tags["ISOBMFF/Track Height"] = it.second.toString()
            }
            location?.let { tags["ISOBMFF/ISO 6709"] = it }
            return tags
        }
    }

    private class BoxReader(stream: InputStream) {
        private val input = DataInputStream(stream)
        var position = 0L
            private set

        fun u8(): Int = input.readUnsignedByte().also { position += 1 }

        fun u16(): Int = input.readUnsignedShort().also { position += 2 }

        fun u32(): Long = (input.readInt().toLong() and 0xffffffffL).also { position += 4 }

        fun u64(): Long = input.readLong().also { position += 8 }

        fun fourCc(): String =
            String(ByteArray(4).also { input.readFully(it) }, Charsets.ISO_8859_1).also {
                position +=
                    4
            }

        fun bytes(n: Int): ByteArray = ByteArray(n).also { input.readFully(it) }.also { position += n }

        fun skipBytes(n: Long) {
            var left = n
            while (left > 0) {
                val skipped = input.skip(left)
                if (skipped <= 0) throw EOFException()
                left -= skipped
            }
            position += n
        }

        fun walk(end: Long, found: Found, parent: String = "") {
            while (position + 8 <= end) {
                val start = position
                var size = u32()
                val type = fourCc()
                if (size == 1L) size = u64()
                if (size == 0L) size = end - start
                if (size < 8) return
                val boxEnd = start + size
                when ("$parent/$type") {
                    "/moov", "/moov/udta", "/moov/trak", "/meta/iprp" -> {
                        walk(boxEnd, found, "$parent/$type")
                    }

                    "/meta" -> {
                        u32() // version and flags
                        walk(boxEnd, found, "/meta")
                    }

                    "/meta/pitm" -> {
                        val version = u8().also { bytes(3) }
                        found.primaryItem = if (version == 0) u16().toLong() else u32()
                    }

                    "/meta/iprp/ipco" -> {
                        readProperties(boxEnd, found)
                    }

                    "/meta/iprp/ipma" -> {
                        readAssociations(found)
                    }

                    "/moov/trak/tkhd" -> {
                        if (found.trackSize == null) readTrackHeader(found)
                    }

                    "/moov/udta/©xyz" -> {
                        val length = u16()
                        u16() // language
                        found.location = String(bytes(length), Charsets.UTF_8).trim()
                    }

                    // 3GPP location: name, role, then 16.16 fixed-point longitude and latitude.
                    "/moov/udta/loci" -> {
                        if (found.location == null) readLoci(boxEnd, found)
                    }
                }
                if (position > boxEnd) return // malformed nesting
                skipBytes(boxEnd - position)
            }
        }

        private fun readProperties(end: Long, found: Found) {
            while (position + 8 <= end) {
                val start = position
                val size = u32()
                val type = fourCc()
                if (size < 8) return
                found.properties +=
                    if (type == "ispe") {
                        u32() // version and flags
                        u32().toInt() to u32().toInt()
                    } else {
                        null
                    }
                skipBytes(start + size - position)
            }
        }

        private fun readAssociations(found: Found) {
            val version = u8()
            val flags = (u8() shl 16) or (u8() shl 8) or u8()
            repeat(u32().toInt()) {
                val item = if (version < 1) u16().toLong() else u32()
                val indexes =
                    List(u8()) {
                        if (flags and 1 != 0) u16() and 0x7fff else u8() and 0x7f
                    }
                found.associations[item] = indexes
            }
        }

        private fun readLoci(end: Long, found: Found) {
            u32() // version and flags
            u16() // language
            while (position < end && u8() != 0) Unit // null-terminated place name
            u8() // role
            val longitude = u32().toInt() / 65536.0
            val latitude = u32().toInt() / 65536.0
            found.location = "%+.5f%+.5f/".format(java.util.Locale.ROOT, latitude, longitude)
        }

        private fun readTrackHeader(found: Found) {
            val version = u8().also { bytes(3) }
            // Times, track ID, reserved, duration: 32 bytes in version 1, 20 in version 0.
            skipBytes(if (version == 1) 32 else 20)
            // Reserved, layer, alternate group, volume, reserved, matrix.
            skipBytes(8 + 2 + 2 + 2 + 2 + 36)
            val width = (u32() shr 16).toInt()
            val height = (u32() shr 16).toInt()
            if (width > 0 && height > 0) found.trackSize = width to height
        }
    }
}
