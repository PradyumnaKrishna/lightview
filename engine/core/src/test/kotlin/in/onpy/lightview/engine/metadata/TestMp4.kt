// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.metadata

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.time.Instant

/**
 * Builds an MP4 laid out as cameras write it without faststart: `ftyp`, a large
 * `mdat` of [mediaBytes], then a `moov` whose `mvhd` carries [creationTime].
 * Enough for metadata-extractor; not a playable video.
 */
internal fun testMp4(creationTime: Instant, mediaBytes: Int): ByteArray {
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
            write(
                ByteBuffer
                    .allocate(8)
                    .putInt(8 + mediaBytes)
                    .put("mdat".toByteArray())
                    .array(),
            )
            write(ByteArray(mediaBytes))
            write(box("moov", mvhd))
        }.toByteArray()
}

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
