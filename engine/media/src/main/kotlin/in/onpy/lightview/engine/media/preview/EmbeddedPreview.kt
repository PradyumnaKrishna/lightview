// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.media.preview
import `in`.onpy.lightview.engine.media.tags.RawTags
import java.util.Base64

/**
 * Read during header extraction and kept until a preview is made, so a grid thumbnail costs no
 * download.
 *
 * @property offset absolute file position.
 */
class EmbeddedPreview(val format: Format, val offset: Long, val length: Int, val properties: ByteArray) {
    enum class Format {
        Jpeg,

        HevcItem,
    }

    companion object {
        const val MAX_LENGTH = 1 shl 20

        const val JPEG_OFFSET_TAG = "JPEG/Exif Thumbnail File Offset"

        fun locate(tags: RawTags): EmbeddedPreview? {
            val values = tags.values
            values["ISOBMFF/Thumbnail Offset"]?.let { offset ->
                val format =
                    when (values["ISOBMFF/Thumbnail Type"]) {
                        "hvc1" -> Format.HevcItem
                        "jpeg" -> Format.Jpeg
                        else -> return@let
                    }
                val length = values["ISOBMFF/Thumbnail Length"]?.toIntOrNull() ?: return@let
                val properties =
                    values["ISOBMFF/Thumbnail Properties"]?.let(Base64.getDecoder()::decode) ?: ByteArray(0)
                return valid(format, offset.toLongOrNull(), length, properties)
            }
            val offset = values[JPEG_OFFSET_TAG]?.toLongOrNull()
            val length = values["Exif Thumbnail/Thumbnail Length"]?.toIntOrNull()
            return valid(Format.Jpeg, offset, length, ByteArray(0))
        }

        private fun valid(format: Format, offset: Long?, length: Int?, properties: ByteArray): EmbeddedPreview? {
            if (offset == null || offset < 0 || length == null || length !in 1..MAX_LENGTH) return null
            if (format == Format.HevcItem && properties.isEmpty()) return null
            return EmbeddedPreview(format, offset, length, properties)
        }
    }
}
