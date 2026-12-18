// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.media.tags
import com.drew.imaging.FileType
import com.drew.imaging.FileTypeDetector
import com.drew.imaging.ImageMetadataReader
import com.drew.imaging.tiff.TiffMetadataReader
import com.drew.lang.Rational
import com.drew.metadata.Metadata
import com.drew.metadata.StringValue
import com.drew.metadata.file.FileTypeDirectory
import com.drew.metadata.xmp.XmpDirectory
import `in`.onpy.lightview.engine.media.preview.EmbeddedPreview
import `in`.onpy.lightview.engine.source.ReadAllowance
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.SourceFile
import `in`.onpy.lightview.engine.source.SourceInputStream
import `in`.onpy.lightview.engine.source.readUpTo
import java.io.BufferedInputStream
import java.util.Date

sealed interface TagReadResult {
    /** @property embedded the bytes of the thumbnail the file embeds, if any. */
    class Read(val tags: RawTags, val embedded: ByteArray? = null) : TagReadResult

    data class Unreadable(val reason: String) : TagReadResult

    data class SourceFailed(val failure: SourceException) : TagReadResult
}

/**
 * Also reads the embedded preview's bytes, so a grid tile needs no download of its own. Bump
 * [EXTRACTOR_VERSION] whenever this output can change.
 */
object TagReader {
    const val EXTRACTOR_VERSION = 5L

    /**
     * The file types each version's change affects, so a bump reads the headers of only those
     * again. A version not listed affects every type, as does a file no type was found for.
     */
    val EXTRACTOR_CHANGES: Map<Long, Set<FileType>> = emptyMap()

    /** Where a dump names its file's type. */
    const val FILE_TYPE_TAG = "File Type/Detected File Type Name"

    /** [UnreadableCause] matches reasons by this prefix. */
    internal const val HEADERS_TOO_LARGE = "Needs more than"

    /** Values longer than this are dropped; they are embedded data, not metadata. */
    private const val MAX_VALUE_LENGTH = 4096

    /** A source failure wins over the parser's error, because truncated input says nothing about the file. */
    fun read(file: SourceFile, maxReadBytes: Long = 16L * 1024 * 1024): TagReadResult {
        val allowance = ReadAllowance(maxReadBytes)
        val streams = mutableListOf<SourceInputStream>()

        val parsed =
            try {
                ParsedPart.of(file, allowance)
            } catch (e: SourceException) {
                return TagReadResult.SourceFailed(e)
            }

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
        val embedded =
            try {
                if (values.containsKey("Exif Thumbnail/Thumbnail Offset")) {
                    exifTiffStart(file)?.let { tiff ->
                        val relative = values["Exif Thumbnail/Thumbnail Offset"]?.toLongOrNull()
                        if (relative != null) values[EmbeddedPreview.JPEG_OFFSET_TAG] = (tiff + relative).toString()
                    }
                }
                EmbeddedPreview.locate(RawTags(values))?.let { preview ->
                    file.readUpTo(preview.offset, preview.length).takeIf { it.size == preview.length }
                }
            } catch (e: SourceException) {
                return TagReadResult.SourceFailed(e)
            }
        return TagReadResult.Read(RawTags(values), embedded)
    }

    /** EXIF thumbnail offsets are relative to this TIFF header, not the file. */
    private fun exifTiffStart(file: SourceFile): Long? {
        if (!file.readUpTo(0, 2).contentEquals(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))) return null
        return file.jpegSegmentAfter(0xE1, EXIF_ID)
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

/** Where the bytes after [id] start in the first [marker] segment before the image data; the caller checks `FF D8`. */
internal fun SourceFile.jpegSegmentAfter(marker: Int, id: ByteArray): Long? {
    var position = 2L
    repeat(MAX_JPEG_SEGMENTS) {
        val header = readUpTo(position, 4)
        if (header.size < 4 || header[0] != 0xFF.toByte()) return null
        val found = header[1].toInt() and 0xFF
        val length = ((header[2].toInt() and 0xFF) shl 8) or (header[3].toInt() and 0xFF)
        if (found == 0xDA || length < 2) return null // image data starts
        if (found == marker && readUpTo(position + 4, id.size).contentEquals(id)) return position + 4 + id.size
        position += 2 + length
    }
    return null
}

private const val MAX_JPEG_SEGMENTS = 32
