// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.preview

import android.content.res.AssetFileDescriptor
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.os.SystemClock
import android.util.Log
import android.util.Size
import `in`.onpy.lightview.engine.preview.EmbeddedPreview
import `in`.onpy.lightview.engine.preview.EncodedImage
import `in`.onpy.lightview.engine.preview.HeifContainer
import `in`.onpy.lightview.engine.preview.MasterInput
import `in`.onpy.lightview.engine.preview.MasterResult
import `in`.onpy.lightview.engine.preview.PreviewCodec
import `in`.onpy.lightview.engine.preview.Previews
import `in`.onpy.lightview.engine.preview.ThumbHash
import `in`.onpy.lightview.engine.preview.ThumbnailInput
import `in`.onpy.lightview.engine.preview.ThumbnailResult
import `in`.onpy.lightview.engine.source.MediaKind
import `in`.onpy.lightview.engine.source.SourceFile
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.Semaphore
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The decoder boundary on Android.
 *
 * - Photos: `ImageDecoder`, which applies JPEG and HEIF rotation itself, decoding
 *   straight to the target size with a software bitmap. Embedded previews decode the
 *   same way, then take the photo's orientation.
 * - Videos: `MediaMetadataRetriever`'s representative frame, scaled while decoding.
 * - Both read the original through a proxy descriptor ([SourceDescriptors]); a source
 *   failure seen there wins over the decoder's own error.
 *
 * One heavy decode runs at a time across the process ([decodeSlot]), so memory stays
 * bounded at about one master-sized bitmap plus decoder buffers.
 */
internal class AndroidPreviewCodec(private val descriptors: SourceDescriptors) : PreviewCodec {
    override fun master(input: MasterInput): MasterResult =
        when (input) {
            is MasterInput.Original -> original(input.file, input.kind)
            is MasterInput.Preview -> preview(input.jpeg, input.orientation)
        }

    private fun preview(jpeg: ByteArray, orientation: Int?): MasterResult {
        decodeSlot.acquire()
        try {
            val bitmap =
                try {
                    orient(decodeBytes(jpeg, ::masterSize), orientation)
                } catch (e: Exception) {
                    return MasterResult.Undecodable("${e.javaClass.simpleName}: ${e.message}".take(500))
                }
            return MasterResult.Encoded(encode(bitmap, Previews.MASTER_QUALITY))
        } finally {
            decodeSlot.release()
        }
    }

    private fun original(file: SourceFile, kind: MediaKind): MasterResult {
        val asked = SystemClock.elapsedRealtime()
        decodeSlot.acquire()
        val started = SystemClock.elapsedRealtime()
        try {
            // Opened inside the try, so a failure to open never keeps the decode slot.
            val descriptor = descriptors.open(file)
            try {
                val bitmap =
                    try {
                        if (kind == MediaKind.Video) videoFrame(descriptor) else photo(descriptor, file.size)
                    } catch (e: Exception) {
                        // Platform decoders throw many types for bad input; only a source failure
                        // means "unknown", everything else means this device cannot decode it.
                        descriptor.sourceFailure?.let { return MasterResult.SourceFailed(it.error, it.message) }
                        return MasterResult.Undecodable("${e.javaClass.simpleName}: ${e.message}".take(500))
                    }
                descriptor.sourceFailure?.let {
                    bitmap?.recycle()
                    return MasterResult.SourceFailed(it.error, it.message)
                }
                bitmap ?: return MasterResult.Undecodable("No frame")
                return MasterResult.Encoded(encode(bitmap, Previews.MASTER_QUALITY))
            } finally {
                descriptor.fd.close()
            }
        } finally {
            decodeSlot.release()
            // Time waiting for the slot, and holding it: for a video that includes reading
            // the frame from the source, since the decoder reads as it decodes.
            val now = SystemClock.elapsedRealtime()
            Log.i(PERF_TAG, "decode $kind ${file.size}B waited=${started - asked}ms held=${now - started}ms")
        }
    }

    override fun thumbnail(input: ThumbnailInput): ThumbnailResult {
        decodeSlot.acquire()
        try {
            val bitmap =
                try {
                    when (input) {
                        is ThumbnailInput.Master -> {
                            decodeBytes(input.webp, ::thumbnailSize)
                        }

                        is ThumbnailInput.Embedded -> {
                            when (input.preview.format) {
                                EmbeddedPreview.Format.Jpeg -> {
                                    orient(decodeBytes(input.bytes, ::thumbnailSize), input.orientation)
                                }

                                EmbeddedPreview.Format.HevcItem -> {
                                    decodeBytes(
                                        HeifContainer.wrap(input.bytes, input.preview.properties),
                                        ::thumbnailSize,
                                    )
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    return ThumbnailResult.Undecodable("${e.javaClass.simpleName}: ${e.message}".take(500))
                }
            val hash = thumbHash(bitmap)
            return ThumbnailResult.Encoded(encode(bitmap, Previews.THUMB_QUALITY), hash)
        } finally {
            decodeSlot.release()
        }
    }

    private fun photo(descriptor: SourceDescriptor, length: Long): Bitmap =
        ImageDecoder.decodeBitmap(
            ImageDecoder.createSource { AssetFileDescriptor(descriptor.fd.dup(), 0, length) },
        ) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            masterSize(info.size).let { decoder.setTargetSize(it.width, it.height) }
        }

    private fun videoFrame(descriptor: SourceDescriptor): Bitmap? =
        MediaMetadataRetriever().use { retriever ->
            retriever.setDataSource(descriptor.fd.fileDescriptor)
            val edge = Previews.MASTER_LONG_EDGE
            // Scaled while decoding, keeping the aspect ratio within edge × edge; rotation applied.
            retriever.getScaledFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, edge, edge)
        }

    private fun decodeBytes(bytes: ByteArray, target: (Size) -> Size): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            target(info.size).let { decoder.setTargetSize(it.width, it.height) }
        }

    // EXIF thumbnails and embedded previews carry no orientation of their own.
    private fun orient(bitmap: Bitmap, orientation: Int?): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            2 -> {
                matrix.setScale(-1f, 1f)
            }

            3 -> {
                matrix.setRotate(180f)
            }

            4 -> {
                matrix.setScale(1f, -1f)
            }

            5 -> {
                matrix.apply {
                    setRotate(90f)
                    postScale(-1f, 1f)
                }
            }

            6 -> {
                matrix.setRotate(90f)
            }

            7 -> {
                matrix.apply {
                    setRotate(-90f)
                    postScale(-1f, 1f)
                }
            }

            8 -> {
                matrix.setRotate(-90f)
            }

            else -> {
                return bitmap
            }
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true).also {
            if (it !== bitmap) bitmap.recycle()
        }
    }

    private fun encode(bitmap: Bitmap, quality: Int): EncodedImage {
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSY, quality, out)
        return EncodedImage(out.toByteArray(), bitmap.width, bitmap.height).also { bitmap.recycle() }
    }

    private fun thumbHash(bitmap: Bitmap): ByteArray {
        val scale = min(1f, ThumbHash.MAX_SIDE.toFloat() / max(bitmap.width, bitmap.height))
        val w = max(1, (bitmap.width * scale).roundToInt())
        val h = max(1, (bitmap.height * scale).roundToInt())
        val small = Bitmap.createScaledBitmap(bitmap, w, h, true)
        val pixels = IntArray(w * h)
        small.getPixels(pixels, 0, w, 0, 0, w, h)
        if (small !== bitmap) small.recycle()
        val rgba = ByteArray(w * h * 4)
        for ((i, argb) in pixels.withIndex()) {
            rgba[i * 4] = (argb shr 16).toByte()
            rgba[i * 4 + 1] = (argb shr 8).toByte()
            rgba[i * 4 + 2] = argb.toByte()
            rgba[i * 4 + 3] = (argb ushr 24).toByte()
        }
        return ThumbHash.encode(w, h, rgba)
    }

    internal companion object {
        /** Logcat tag of timing lines, for measuring where download time goes. */
        const val PERF_TAG = "LightViewPerf"

        /** One heavy decode at a time across the process, shared with [in.onpy.lightview.engine.android.Originals]. */
        val decodeSlot = Semaphore(1)

        fun masterSize(size: Size): Size =
            scaled(
                size,
                min(
                    1f,
                    Previews.MASTER_LONG_EDGE.toFloat() / max(size.width, size.height),
                ),
            )

        fun thumbnailSize(size: Size): Size {
            val shortSide = min(size.width, size.height).toFloat()
            val longSide = max(size.width, size.height).toFloat()
            return scaled(
                size,
                minOf(1f, Previews.THUMB_SHORT_EDGE / shortSide, Previews.THUMB_MAX_LONG_EDGE / longSide),
            )
        }

        fun scaled(size: Size, scale: Float) =
            Size(max(1, (size.width * scale).roundToInt()), max(1, (size.height * scale).roundToInt()))
    }
}
