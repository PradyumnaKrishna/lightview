// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.metadata

import com.drew.imaging.ImageMetadataReader
import com.drew.lang.Rational
import com.drew.metadata.StringValue
import com.drew.metadata.xmp.XmpDirectory
import java.io.InputStream
import java.util.Date

/**
 * Reads all tags from a media stream with metadata-extractor.
 *
 * Bump [EXTRACTOR_VERSION] whenever this output can change (library upgrade or
 * formatting change): kept tag dumps from older versions are then re-parsed from
 * kept header blocks, without downloading.
 */
object TagReader {
    const val EXTRACTOR_VERSION = 1L

    /** Values longer than this are dropped; they are embedded data, not metadata. */
    private const val MAX_VALUE_LENGTH = 4096

    /**
     * Reads [open]'s stream with metadata-extractor, then (for MP4, MOV and HEIF)
     * a second stream with [IsoBoxes] for what the library does not expose.
     *
     * @param open returns a fresh stream from the start of the file; called twice.
     * @throws Exception when the format is unknown or the file is malformed; the
     *   library throws a variety of runtime exceptions for corrupt input.
     */
    fun read(open: () -> InputStream, length: Long): RawTags {
        val metadata = open().use { ImageMetadataReader.readMetadata(it, length) }
        val values = linkedMapOf<String, String>()
        for (directory in metadata.directories) {
            for (tag in directory.tags) {
                val text = format(directory.getObject(tag.tagType)) ?: continue
                // Some directories repeat (one per track or ICC copy); the first wins.
                values.putIfAbsent("${directory.name}/${tag.tagName}", text)
            }
            if (directory is XmpDirectory) {
                for ((path, value) in directory.xmpProperties) {
                    if (value.length <= MAX_VALUE_LENGTH) values.putIfAbsent("XMP/$path", value)
                }
            }
        }
        // Supplementary and best-effort: a malformed box must not lose the main tags.
        runCatching { open().use { IsoBoxes.read(it, length) } }.getOrNull()?.let(values::putAll)
        return RawTags(values)
    }

    private fun format(value: Any?): String? {
        val text =
            when (value) {
                null, is ByteArray -> return null
                is Date -> value.toInstant().toString()
                is Rational -> "${value.numerator}/${value.denominator}"
                is StringValue -> value.toString()
                is Array<*> -> value.joinToString(" ") { format(it) ?: "" }
                is IntArray -> value.joinToString(" ")
                is LongArray -> value.joinToString(" ")
                is ShortArray -> value.joinToString(" ")
                is FloatArray -> value.joinToString(" ")
                is DoubleArray -> value.joinToString(" ")
                else -> value.toString()
            }
        return text.trim().takeIf { it.isNotEmpty() && it.length <= MAX_VALUE_LENGTH }
    }
}
