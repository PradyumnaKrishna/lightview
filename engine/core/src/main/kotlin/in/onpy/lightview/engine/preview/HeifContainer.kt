// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.preview

import java.nio.ByteBuffer

/** The smallest HEIF declaring a bare thumbnail item as its primary image, so a platform decoder can decode it. */
object HeifContainer {
    /**
     * @param properties the item's property boxes, concatenated, as found in the
     *   original file's `ipco` (see [EmbeddedPreview.properties]).
     */
    fun wrap(data: ByteArray, properties: ByteArray, itemType: String = "hvc1"): ByteArray {
        val ftyp = box("ftyp", "heic".ascii() + int(0) + "mif1".ascii() + "heic".ascii())
        // The data offset is a fixed-width field, so the meta size does not depend on it.
        val probe = meta(itemType, properties, dataOffset = 0, dataLength = data.size)
        val dataOffset = ftyp.size + probe.size + 8
        val meta = meta(itemType, properties, dataOffset, data.size)
        return ftyp + meta + box("mdat", data)
    }

    private fun meta(itemType: String, properties: ByteArray, dataOffset: Int, dataLength: Int): ByteArray {
        val hdlr = fullBox("hdlr", int(0) + "pict".ascii() + ByteArray(12) + byteArrayOf(0))
        val pitm = fullBox("pitm", short(1))
        // iloc v0: 4-byte offsets and lengths, no base offset; one item, one extent.
        val iloc =
            fullBox(
                "iloc",
                byteArrayOf(0x44, 0x00) + short(1) + short(1) + short(0) + short(1) + int(dataOffset) + int(dataLength),
            )
        val infe = fullBox("infe", short(1) + short(0) + itemType.ascii() + byteArrayOf(0), version = 2)
        val iinf = fullBox("iinf", short(1) + infe)
        val count = propertyCount(properties)
        // Every association is marked essential, as decoders may require for hvcC.
        val ipma =
            fullBox(
                "ipma",
                int(1) + short(1) + byteArrayOf(count.toByte()) + ByteArray(count) { (0x80 or (it + 1)).toByte() },
            )
        val iprp = box("iprp", box("ipco", properties) + ipma)
        return fullBox("meta", hdlr + pitm + iloc + iinf + iprp)
    }

    private fun propertyCount(properties: ByteArray): Int {
        val buffer = ByteBuffer.wrap(properties)
        var count = 0
        while (buffer.remaining() >= 8) {
            val size = buffer.getInt(buffer.position())
            require(size in 8..buffer.remaining()) { "Malformed property boxes" }
            buffer.position(buffer.position() + size)
            count++
        }
        require(count in 1..127) { "Unsupported property count $count" }
        return count
    }

    private fun box(type: String, body: ByteArray): ByteArray = int(8 + body.size) + type.ascii() + body

    private fun fullBox(type: String, body: ByteArray, version: Int = 0): ByteArray =
        box(type, byteArrayOf(version.toByte(), 0, 0, 0) + body)

    private fun int(v: Int) = ByteBuffer.allocate(4).putInt(v).array()

    private fun short(v: Int) = ByteBuffer.allocate(2).putShort(v.toShort()).array()

    private fun String.ascii() = toByteArray(Charsets.ISO_8859_1)
}
