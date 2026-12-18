// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.media.tags
import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.Base64

/**
 * ISO base media facts metadata-extractor does not expose but Immich relies on via ExifTool.
 * A HEIF's primary size comes from `pitm` → `ipma` → `ispe`: the first `ispe` is often a grid
 * tile, and EXIF sizes can be stale.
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

    /**
     * The first top-level `moof`, else [length]: in a fragmented video, what follows can be
     * thousands of `moof` and `mdat` pairs, each header a block fetched.
     */
    fun headersEnd(stream: InputStream, length: Long): Long {
        val input = DataInputStream(stream)
        var position = 0L
        try {
            repeat(MAX_TOP_LEVEL) { index ->
                var size = input.readInt().toLong() and 0xffffffffL
                val type = String(ByteArray(4).also { input.readFully(it) }, Charsets.ISO_8859_1)
                var header = 8L
                if (size == 1L) {
                    size = input.readLong()
                    header = 16
                }
                if ((index == 0 && type != "ftyp") || size < header) return length
                if (type == "moof") return position
                position += size
                var left = size - header
                while (left > 0) {
                    val skipped = input.skip(left)
                    if (skipped <= 0) return length
                    left -= skipped
                }
            }
        } catch (_: Exception) {
            // Not a box walk the parsers could do either; they report it.
        }
        return length
    }

    private const val MAX_TOP_LEVEL = 64

    private fun looksLikeIsoBmff(reader: BoxReader): Boolean {
        val size = reader.u32()
        val type = reader.fourCc()
        reader.skipBytes(size - 8)
        return type == "ftyp"
    }

    private class Found {
        var primaryItem: Long? = null
        val properties = mutableListOf<Property>() // ipco entries, in order
        val associations = mutableMapOf<Long, List<Int>>() // item ID → 1-based ipco indexes
        val itemTypes = mutableMapOf<Long, String>() // iinf
        val thumbnails = mutableListOf<Pair<Long, List<Long>>>() // iref thmb: from → to
        val extents = mutableMapOf<Long, List<Pair<Long, Long>>>() // iloc, file-based items: (offset, length)
        var trackSize: Pair<Int, Int>? = null
        var location: String? = null

        fun toTags(): Map<String, String> {
            val tags = linkedMapOf<String, String>()
            val primary =
                primaryItem?.let { item ->
                    associations[item]?.firstNotNullOfOrNull { index -> properties.getOrNull(index - 1)?.size }
                }
            thumbnailTags(tags)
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

        private fun thumbnailTags(tags: MutableMap<String, String>) {
            val primary = primaryItem ?: return
            val (item, type, extent) =
                thumbnails.firstNotNullOfOrNull { (from, to) ->
                    val type = itemTypes[from]?.takeIf { primary in to && it in THUMBNAIL_TYPES }
                    val extent = extents[from]?.singleOrNull()?.takeIf { it.second in 1..MAX_THUMBNAIL_BYTES }
                    if (type != null && extent != null) Triple(from, type, extent) else null
                } ?: return
            val boxes = associations[item].orEmpty().mapNotNull { properties.getOrNull(it - 1)?.raw }
            tags["ISOBMFF/Thumbnail Type"] = type
            tags["ISOBMFF/Thumbnail Offset"] = extent.first.toString()
            tags["ISOBMFF/Thumbnail Length"] = extent.second.toString()
            if (boxes.isNotEmpty()) {
                tags["ISOBMFF/Thumbnail Properties"] =
                    Base64.getEncoder().encodeToString(boxes.reduce { a, b -> a + b })
            }
        }
    }

    private class Property(val size: Pair<Int, Int>?, val raw: ByteArray?)

    private val THUMBNAIL_TYPES = setOf("hvc1", "av01", "jpeg")
    private const val MAX_THUMBNAIL_BYTES = 1L shl 20
    private const val MAX_PROPERTY_BYTES = 4096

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

                    "/meta/iinf" -> {
                        readItemInfo(boxEnd, found)
                    }

                    "/meta/iref" -> {
                        readReferences(boxEnd, found)
                    }

                    "/meta/iloc" -> {
                        readLocations(found)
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
                    if (size <= MAX_PROPERTY_BYTES) {
                        val body = bytes((size - 8).toInt())
                        val raw = ByteArray(size.toInt())
                        ByteBuffer
                            .wrap(raw)
                            .putInt(size.toInt())
                            .put(type.toByteArray(Charsets.ISO_8859_1))
                            .put(body)
                        val ispe = if (type == "ispe" && body.size >= 12) ByteBuffer.wrap(body, 4, 8) else null
                        Property(ispe?.let { it.int to it.int }, raw)
                    } else {
                        Property(null, null)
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

        private fun readItemInfo(end: Long, found: Found) {
            val version = u8().also { bytes(3) }
            if (version == 0) u16() else u32() // entry count; the boxes follow
            while (position + 8 <= end) {
                val start = position
                val size = u32()
                val type = fourCc()
                if (size < 8) return
                if (type == "infe") {
                    val infeVersion = u8().also { bytes(3) }
                    if (infeVersion >= 2) {
                        val item = if (infeVersion == 2) u16().toLong() else u32()
                        u16() // protection index
                        found.itemTypes[item] = fourCc()
                    }
                }
                skipBytes(start + size - position)
            }
        }

        private fun readReferences(end: Long, found: Found) {
            val version = u8().also { bytes(3) }

            fun id() = if (version == 0) u16().toLong() else u32()
            while (position + 8 <= end) {
                val start = position
                val size = u32()
                val type = fourCc()
                if (size < 8) return
                val from = id()
                val to = List(u16()) { id() }
                if (type == "thmb") found.thumbnails += from to to
                skipBytes(start + size - position)
            }
        }

        private fun readLocations(found: Found) {
            val version = u8().also { bytes(3) }
            val sizes = u16()
            val offsetSize = sizes shr 12
            val lengthSize = (sizes shr 8) and 0xf
            val baseOffsetSize = (sizes shr 4) and 0xf
            val indexSize = if (version >= 1) sizes and 0xf else 0
            val count = if (version < 2) u16().toLong() else u32()
            for (i in 0 until count) {
                val item = if (version < 2) u16().toLong() else u32()
                val method = if (version >= 1) u16() and 0xf else 0
                u16() // data reference index
                val base = sized(baseOffsetSize)
                val list =
                    List(u16()) {
                        sized(indexSize)
                        val offset = sized(offsetSize)
                        base + offset to sized(lengthSize)
                    }
                // Only construction method 0 (file offsets) can be read straight from the file.
                if (method == 0) found.extents[item] = list
            }
        }

        private fun sized(bytes: Int): Long =
            when (bytes) {
                0 -> 0
                4 -> u32()
                8 -> u64()
                else -> throw EOFException("Unsupported iloc field size $bytes")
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
