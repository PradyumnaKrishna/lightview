// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.metadata

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/**
 * Builds a JPEG header carrying chosen EXIF tags, followed by [padding] bytes that
 * stand in for image data. Enough for metadata-extractor; not a decodable image.
 *
 * @param thumbnail bytes stored as the EXIF (IFD1) thumbnail, if any.
 */
internal fun testJpeg(
    dateTimeOriginal: String,
    offset: String? = null,
    orientation: Int = 1,
    padding: Int = 512 * 1024,
    thumbnail: ByteArray? = null,
): ByteArray {
    val strings = listOfNotNull(dateTimeOriginal, offset).map { (it + "\u0000").toByteArray(Charsets.US_ASCII) }
    val exifIfdOffset = 8 + 2 + 2 * 12 + 4
    val exifEntries = strings.size
    var dataOffset = exifIfdOffset + 2 + exifEntries * 12 + 4

    val ifd1Offset = dataOffset + strings.sumOf { it.size }
    val thumbnailOffset = ifd1Offset + 2 + 2 * 12 + 4
    val tiff = ByteBuffer.allocate(if (thumbnail == null) ifd1Offset else thumbnailOffset + thumbnail.size)
    tiff.put(byteArrayOf(0x4d, 0x4d, 0, 0x2a)).putInt(8)
    // IFD0: Orientation, pointer to the Exif sub-IFD.
    tiff.putShort(2)
    tiff
        .putShort(0x0112)
        .putShort(3)
        .putInt(1)
        .putShort(orientation.toShort())
        .putShort(0)
    tiff
        .putShort(0x8769.toShort())
        .putShort(4)
        .putInt(1)
        .putInt(exifIfdOffset)
    tiff.putInt(if (thumbnail == null) 0 else ifd1Offset)
    // Exif IFD: DateTimeOriginal (0x9003), OffsetTimeOriginal (0x9011).
    tiff.putShort(exifEntries.toShort())
    listOf(0x9003, 0x9011).zip(strings).forEach { (tag, bytes) ->
        tiff
            .putShort(tag.toShort())
            .putShort(2)
            .putInt(bytes.size)
            .putInt(dataOffset)
        dataOffset += bytes.size
    }
    tiff.putInt(0)
    strings.forEach { tiff.put(it) }
    if (thumbnail != null) {
        // IFD1: JPEGInterchangeFormat (offset) and its length, then the thumbnail itself.
        tiff.putShort(2)
        tiff
            .putShort(0x0201)
            .putShort(4)
            .putInt(1)
            .putInt(thumbnailOffset)
        tiff
            .putShort(0x0202)
            .putShort(4)
            .putInt(1)
            .putInt(thumbnail.size)
        tiff.putInt(0)
        tiff.put(thumbnail)
    }

    val app1 = "Exif\u0000\u0000".toByteArray(Charsets.US_ASCII) + tiff.array()
    return ByteArrayOutputStream()
        .apply {
            write(byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 0xe1.toByte()))
            write((app1.size + 2) shr 8)
            write((app1.size + 2) and 0xff)
            write(app1)
            write(byteArrayOf(0xff.toByte(), 0xda.toByte())) // start of scan: parsers stop here
            write(ByteArray(padding))
            write(byteArrayOf(0xff.toByte(), 0xd9.toByte()))
        }.toByteArray()
}
