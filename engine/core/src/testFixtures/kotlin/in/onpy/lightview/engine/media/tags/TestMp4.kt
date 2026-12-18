// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.media.tags
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.time.Instant

/**
 * Builds an MP4 laid out as cameras write it without faststart: `ftyp`, a large
 * `mdat` of [mediaBytes], then a `moov` whose `mvhd` carries [creationTime].
 * Enough for metadata-extractor; not a playable video.
 *
 * With [fragments] above zero it is laid out as a fragmented video instead: `ftyp`, `moov`,
 * then that many `moof` and `mdat` pairs, each `mdat` of [mediaBytes].
 *
 * [xmp], when given, is a packet in an XMP `uuid` box right after the `moov`, as Adobe tools append it.
 */
fun testMp4(creationTime: Instant, mediaBytes: Int, fragments: Int = 0, xmp: String? = null): ByteArray {
    val secondsSince1904 = creationTime.epochSecond + 2_082_844_800L
    val mvhd =
        ByteBuffer
            .allocate(108)
            .putInt(108)
            .put("mvhd".toByteArray())
            .putInt(0) // version and flags
            .putInt(secondsSince1904.toInt())
            .putInt(secondsSince1904.toInt())
            .putInt(1000) // timescale
            .putInt(5000) // duration: 5 s
            .putInt(0x00010000) // rate 1.0
            .putShort(0x0100) // volume 1.0
            .put(ByteArray(10))
            .put(identityMatrix())
            .put(ByteArray(24))
            .putInt(2) // next track ID
            .array()
    return ByteArrayOutputStream()
        .apply {
            write(box("ftyp", "isom".toByteArray() + ByteArray(4) + "isommp42".toByteArray()))

            fun writeXmp() = xmp?.let { write(box("uuid", XMP_UUID + it.toByteArray())) }
            if (fragments > 0) {
                write(box("moov", mvhd))
                writeXmp()
                repeat(fragments) {
                    write(box("moof", ByteArray(8)))
                    write(box("mdat", ByteArray(mediaBytes)))
                }
                return@apply
            }
            write(
                ByteBuffer
                    .allocate(8)
                    .putInt(8 + mediaBytes)
                    .put("mdat".toByteArray())
                    .array(),
            )
            write(ByteArray(mediaBytes))
            write(box("moov", mvhd))
            writeXmp()
        }.toByteArray()
}

private val XMP_UUID =
    byteArrayOf(
        0xbe.toByte(),
        0x7a,
        0xcf.toByte(),
        0xcb.toByte(),
        0x97.toByte(),
        0xa9.toByte(),
        0x42,
        0xe8.toByte(),
        0x9c.toByte(),
        0x71,
        0x99.toByte(),
        0x94.toByte(),
        0x91.toByte(),
        0xe3.toByte(),
        0xaf.toByte(),
        0xac.toByte(),
    )

private fun box(type: String, body: ByteArray): ByteArray =
    ByteBuffer
        .allocate(8 + body.size)
        .putInt(8 + body.size)
        .put(type.toByteArray())
        .put(body)
        .array()

private fun identityMatrix(): ByteArray =
    ByteBuffer
        .allocate(36)
        .putInt(0x00010000)
        .putInt(0)
        .putInt(0)
        .putInt(0)
        .putInt(0x00010000)
        .putInt(0)
        .putInt(0)
        .putInt(0)
        .putInt(0x40000000)
        .array()
