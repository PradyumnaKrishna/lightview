// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.preview

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.inspector.frame.FrameExtractor
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.SourceFile
import java.io.IOException
import java.nio.ByteBuffer
import java.time.Duration
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * One representative frame of a video, for its master preview, through Media3's
 * `FrameExtractor`: ExoPlayer chooses the decoder the way playback does, hardware
 * first and then every other decoder on the phone that declares the format and
 * profile, and renders the frame through OpenGL, tone-mapping HDR (HLG, PQ, Dolby
 * Vision's base layer) to SDR. So a phone that can play a video can make its poster.
 * The platform's `MediaMetadataRetriever` cannot promise that: it decodes with its
 * own choice of decoder, and on a Pixel gets no frame from an iPhone's Dolby Vision
 * HEVC that the hardware decoder plays.
 *
 * The video is read through its [SourceFile] directly, so reads are metered and
 * counted like every other, and only as far as the frame needs. A source failure
 * during the read is reported as such, never as the video being undecodable.
 *
 * @param timeout how long a frame may take, reading included; past it the video
 *   counts as giving no frame.
 */
@OptIn(UnstableApi::class)
internal class VideoFrames(private val context: Context, private val timeout: Duration = Duration.ofMinutes(2)) {
    sealed interface Result {
        class Frame(val bitmap: Bitmap) : Result

        class SourceFailed(val failure: SourceException) : Result

        class NoFrame(val reason: String) : Result
    }

    fun frame(file: SourceFile, edge: Int): Result {
        val sourceFailure = AtomicReference<SourceException>()
        val mediaSource =
            ProgressiveMediaSource.Factory { SourceFileDataSource(file) { sourceFailure.compareAndSet(null, it) } }
        val frame =
            try {
                FrameExtractor
                    .Builder(context, MediaItem.fromUri(SOURCE_URI))
                    .setMediaSourceFactory(mediaSource)
                    .build()
                    .use { it.thumbnail.get(timeout.toMillis(), TimeUnit.MILLISECONDS) }
            } catch (e: ExecutionException) {
                sourceFailure.get()?.let { return Result.SourceFailed(it) }
                return Result.NoFrame(describe(e.cause ?: e))
            } catch (_: TimeoutException) {
                sourceFailure.get()?.let { return Result.SourceFailed(it) }
                return Result.NoFrame("No frame within ${timeout.toSeconds()} s")
            }
        sourceFailure.get()?.let {
            frame.bitmap.recycle()
            return Result.SourceFailed(it)
        }
        return Result.Frame(fit(frame.bitmap, edge))
    }

    private fun fit(bitmap: Bitmap, edge: Int): Bitmap {
        val scale = min(1f, edge.toFloat() / max(bitmap.width, bitmap.height))
        val argb = if (bitmap.config == Bitmap.Config.ARGB_8888) bitmap else bitmap.copy(Bitmap.Config.ARGB_8888, false)
        val fitted =
            Bitmap.createScaledBitmap(
                argb,
                max(1, (bitmap.width * scale).roundToInt()),
                max(1, (bitmap.height * scale).roundToInt()),
                true,
            )
        if (argb !== fitted) argb.recycle()
        if (bitmap !== argb && bitmap !== fitted) bitmap.recycle()
        return fitted
    }

    private fun describe(error: Throwable): String =
        listOfNotNull(error, error.cause).joinToString(" ← ") { "${it.javaClass.simpleName}: ${it.message}" }.take(500)

    private class SourceFileDataSource(
        private val file: SourceFile,
        private val onSourceFailure: (SourceException) -> Unit,
    ) : BaseDataSource(false) {
        private var uri: Uri? = null
        private var position = 0L
        private var remaining = 0L

        override fun open(dataSpec: DataSpec): Long {
            transferInitializing(dataSpec)
            if (dataSpec.position > file.size) throw IOException("Position ${dataSpec.position} is past the end")
            uri = dataSpec.uri
            position = dataSpec.position
            remaining = if (dataSpec.length == C.LENGTH_UNSET.toLong()) file.size - position else dataSpec.length
            transferStarted(dataSpec)
            return remaining
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (remaining == 0L) return C.RESULT_END_OF_INPUT
            val n =
                try {
                    file.read(position, ByteBuffer.wrap(buffer, offset, min(length.toLong(), remaining).toInt()))
                } catch (e: SourceException) {
                    onSourceFailure(e)
                    throw IOException(e.message, e)
                }
            if (n < 0) return C.RESULT_END_OF_INPUT
            position += n
            remaining -= n
            bytesTransferred(n)
            return n
        }

        override fun getUri(): Uri? = uri

        override fun close() {
            if (uri != null) {
                uri = null
                transferEnded()
            }
        }
    }

    private companion object {
        val SOURCE_URI: Uri = Uri.parse("lightview://original")
    }
}
