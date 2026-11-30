// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.metadata

import com.drew.imaging.FileType
import com.drew.imaging.FileTypeDetector
import com.drew.imaging.ImageMetadataReader
import com.drew.imaging.tiff.TiffMetadataReader
import com.drew.lang.Rational
import com.drew.metadata.Metadata
import com.drew.metadata.StringValue
import com.drew.metadata.file.FileTypeDirectory
import com.drew.metadata.xmp.XmpDirectory
import `in`.onpy.lightview.engine.io.ReadAllowance
import `in`.onpy.lightview.engine.io.SourceInputStream
import `in`.onpy.lightview.engine.io.readUpTo
import `in`.onpy.lightview.engine.preview.EmbeddedPreview
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.SourceFile
import java.io.BufferedInputStream
import java.nio.ByteBuffer
import java.util.Date

/** Outcome of reading one file's tags. */
sealed interface TagReadResult {
    data class Read(val tags: RawTags) : TagReadResult

    data class Unreadable(val reason: String) : TagReadResult

    data class SourceFailed(val failure: SourceException) : TagReadResult
}

/**
 * Also reads the embedded preview's bytes, so they are kept with the header blocks and grid
 * thumbnails need no download. Bump [EXTRACTOR_VERSION] whenever this output can change.
 */
object TagReader {
    // 4: release builds parsed nothing in most files until metadata-extractor's
    // reflectively created classes were kept from shrinking; re-parse what they recorded.
    // 5: TIFF-family files are read by seeking, so those with a directory far into the file
    // are read at all, not refused as needing too many header bytes, and an ISO file is read
    // only up to its first `moof`, not through the fragments.
    const val EXTRACTOR_VERSION = 5L

    /** [UnreadableCause] matches reasons by this prefix. */
    internal const val HEADERS_TOO_LARGE = "Needs more than"

    /** Values longer than this are dropped; they are embedded data, not metadata. */
    private const val MAX_VALUE_LENGTH = 4096

    /** A source failure wins over the parser's error, because truncated input says nothing about the file. */
    fun read(file: SourceFile, maxReadBytes: Long = 16L * 1024 * 1024): TagReadResult {
        val allowance = ReadAllowance(maxReadBytes)
        val streams = mutableListOf<SourceInputStream>()

        val headersEnd =
            SourceInputStream(file, allowance).also(streams::add).use { IsoBoxes.headersEnd(it, file.size) }
        streams.firstNotNullOfOrNull { it.sourceFailure }?.let { return TagReadResult.SourceFailed(it) }
        val parsed = if (headersEnd < file.size) Prefix(file, headersEnd) else file

        fun open() = SourceInputStream(parsed, allowance).also(streams::add)

        var seeking: SeekingReader? = null

        fun sourceFailure() = streams.firstNotNullOfOrNull { it.sourceFailure } ?: seeking?.sourceFailure

        val metadata =
            try {
                open().use { stream ->
                    val buffered = BufferedInputStream(stream)
                    val type = FileTypeDetector.detectFileType(buffered)
                    if (type in TIFF_FAMILY) {
                        TiffMetadataReader
                            .readMetadata(
                                SeekingReader(parsed, allowance).also { seeking = it },
                            ).addFileType(type)
                    } else {
                        ImageMetadataReader.readMetadata(buffered, parsed.size, type).addFileType(type)
                    }
                }
            } catch (e: Exception) {
                sourceFailure()?.let { return TagReadResult.SourceFailed(it) }
                return TagReadResult.Unreadable(
                    if (allowance.exhausted) "$HEADERS_TOO_LARGE $maxReadBytes bytes of headers" else describe(e),
                )
            }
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
        values.putAll(open().use { IsoBoxes.read(it, parsed.size) })
        // Parsers record read errors and return partial tags; never trust those.
        sourceFailure()?.let { return TagReadResult.SourceFailed(it) }
        try {
            if (values.containsKey("Exif Thumbnail/Thumbnail Offset")) {
                exifTiffStart(file)?.let { tiff ->
                    val relative = values["Exif Thumbnail/Thumbnail Offset"]?.toLongOrNull()
                    if (relative != null) values[EmbeddedPreview.JPEG_OFFSET_TAG] = (tiff + relative).toString()
                }
            }
            EmbeddedPreview.locate(RawTags(values))?.let { file.readUpTo(it.offset, it.length) }
        } catch (e: SourceException) {
            return TagReadResult.SourceFailed(e)
        }
        return TagReadResult.Read(RawTags(values))
    }

    /** EXIF thumbnail offsets are relative to this TIFF header, not the file. */
    private fun exifTiffStart(file: SourceFile): Long? {
        if (!file.readUpTo(0, 2).contentEquals(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))) return null
        var position = 2L
        repeat(MAX_JPEG_SEGMENTS) {
            val header = file.readUpTo(position, 4)
            if (header.size < 4 || header[0] != 0xFF.toByte()) return null
            val marker = header[1].toInt() and 0xFF
            val length = ((header[2].toInt() and 0xFF) shl 8) or (header[3].toInt() and 0xFF)
            if (marker == 0xDA || length < 2) return null // image data starts; no EXIF before it
            if (marker == 0xE1 && file.readUpTo(position + 4, 6).contentEquals(EXIF_ID)) return position + 10
            position += 2 + length
        }
        return null
    }

    /** The first [size] bytes of [file]. */
    private class Prefix(private val file: SourceFile, override val size: Long) : SourceFile by file {
        override fun read(position: Long, dst: ByteBuffer): Int {
            if (position >= size) return -1
            val room = minOf(dst.remaining().toLong(), size - position).toInt()
            return file.read(position, dst.duplicate().limit(dst.position() + room)).also {
                if (it > 0) dst.position(dst.position() + it)
            }
        }
    }

    private fun Metadata.addFileType(type: FileType) = also { addDirectory(FileTypeDirectory(type)) }

    private val TIFF_FAMILY =
        setOf(
            FileType.Tiff,
            FileType.Arw,
            FileType.Cr2,
            FileType.Nef,
            FileType.Orf,
            FileType.Rw2,
            FileType.Dng,
            FileType.GoPro,
            FileType.Kdc,
            FileType.ThreeFR,
            FileType.Pef,
            FileType.Srw,
        )

    private const val MAX_JPEG_SEGMENTS = 32
    private val EXIF_ID = "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1)

    private fun describe(e: Exception) = "${e.javaClass.simpleName}: ${e.message}".take(500)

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
