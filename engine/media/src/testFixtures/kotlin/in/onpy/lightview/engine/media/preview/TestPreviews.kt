// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.media.preview
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

// Stand-ins for camera files: JPEG markers that previews are found and measured by, then
// filler. Enough for LargePreview, not decodable.

fun previewJpeg(width: Int, height: Int, size: Int, exif: Boolean = false): ByteArray {
    val out = ByteArrayOutputStream()
    out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
    if (exif) segment(out, 0xE1, "Exif\u0000\u0000MM\u0000*".toByteArray(Charsets.ISO_8859_1) + ByteArray(40))
    segment(out, 0xC4, ByteArray(30)) // a Huffman table before the frame header, as encoders write
    val frame =
        ByteBuffer
            .allocate(15)
            .put(8)
            .putShort(height.toShort())
            .putShort(width.toShort())
            .put(3)
    segment(out, 0xC0, frame.array())
    segment(out, 0xDA, ByteArray(10))
    out.write(ByteArray(size - out.size() - 2) { 0x55 })
    out.write(byteArrayOf(0xFF.toByte(), 0xD9.toByte()))
    return out.toByteArray()
}

/**
 * A DNG-like TIFF: IFD0 (orientation, one SubIFD) and a SubIFD holding [preview] as a
 * single JPEG strip, placed after [rawBytes] of sensor data as cameras write it.
 */
fun testDng(preview: ByteArray, rawBytes: Int = 4 shl 20, orientation: Int = 1): ByteArray {
    val subIfd = 8 + 2 + 2 * 12 + 4
    val raw = subIfd + 2 + 3 * 12 + 4
    val previewAt = raw + rawBytes
    val tiff = ByteBuffer.allocate(previewAt + preview.size).order(ByteOrder.LITTLE_ENDIAN)
    tiff.put(byteArrayOf(0x49, 0x49, 0x2a, 0)).putInt(8)
    tiff.putShort(2)
    entry(tiff, 0x0112, type = 3, orientation)
    entry(tiff, 0x014A, type = 4, subIfd)
    tiff.putInt(0)
    tiff.putShort(3)
    entry(tiff, 0x0103, type = 3, 7)
    entry(tiff, 0x0111, type = 4, previewAt)
    entry(tiff, 0x0117, type = 4, preview.size)
    tiff.putInt(0)
    tiff.position(previewAt)
    tiff.put(preview)
    return tiff.array()
}

/**
 * A JPEG of [primarySize] bytes followed by [second], listed in an MPF index with MP
 * type [type]: 0x010002 for a camera's full-HD preview, 0 for an Ultra HDR gain map.
 * With [exif], an EXIF segment comes first, as cameras write it.
 */
fun mpfJpeg(second: ByteArray, type: Int, primarySize: Int = 2 shl 20, exif: Boolean = false): ByteArray {
    val app1 = if (exif) "Exif\u0000\u0000MM\u0000*".toByteArray(Charsets.ISO_8859_1) + ByteArray(40) else null
    // APP2: "MPF\0", then a big-endian TIFF header whose IFD has the MP Entry list (0xB002).
    val tiffSize = 8 + 2 + 12 + 4 + 2 * 16
    val app2Start = 2 + (app1?.let { 4 + it.size } ?: 0)
    val tiffStart = app2Start + 4 + 4
    val mpf = ByteBuffer.allocate(4 + tiffSize)
    mpf.put("MPF\u0000".toByteArray(Charsets.US_ASCII))
    mpf.put(byteArrayOf(0x4D, 0x4D, 0, 0x2a)).putInt(8)
    mpf.putShort(1)
    mpf
        .putShort(0xB002.toShort())
        .putShort(7)
        .putInt(32)
        .putInt(8 + 2 + 12 + 4)
    mpf.putInt(0)
    val secondAt = primarySize
    // The primary (offset 0), then the second image, its offset relative to the TIFF header.
    mpf
        .putInt(0x20030000)
        .putInt(primarySize)
        .putInt(0)
        .putInt(0)
    mpf
        .putInt(type)
        .putInt(second.size)
        .putInt(secondAt - tiffStart)
        .putInt(0)
    val out = ByteArrayOutputStream()
    out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
    app1?.let { segment(out, 0xE1, it) }
    segment(out, 0xE2, mpf.array())
    segment(out, 0xDA, ByteArray(10))
    out.write(ByteArray(primarySize - out.size()))
    out.write(second)
    return out.toByteArray()
}

private fun segment(out: ByteArrayOutputStream, marker: Int, payload: ByteArray) {
    out.write(0xFF)
    out.write(marker)
    out.write((payload.size + 2) shr 8)
    out.write((payload.size + 2) and 0xFF)
    out.write(payload)
}

private fun entry(tiff: ByteBuffer, tag: Int, type: Int, value: Int) {
    tiff.putShort(tag.toShort()).putShort(type.toShort()).putInt(1)
    if (type == 3) tiff.putShort(value.toShort()).putShort(0) else tiff.putInt(value)
}
