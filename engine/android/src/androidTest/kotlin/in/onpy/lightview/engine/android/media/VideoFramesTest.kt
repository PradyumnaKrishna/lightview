// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.media

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import `in`.onpy.lightview.engine.android.engine
import `in`.onpy.lightview.engine.android.media.VideoFrames
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.SourceFile
import org.junit.Test
import org.junit.runner.RunWith
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import kotlin.test.assertEquals
import kotlin.test.assertIs

@RunWith(AndroidJUnit4::class)
class VideoFramesTest {
    // ffmpeg -f lavfi -i "color=size=160x120:rate=10,geq=random(1)*255:128:128" -t 3 -c:v libx264
    //   -pix_fmt yuv420p -preset veryfast -crf 18 -g 10 moov-at-end.mp4
    private val video =
        InstrumentationRegistry
            .getInstrumentation()
            .context.assets
            .open("moov-at-end.mp4")
            .use { it.readBytes() }

    private fun original(onRead: () -> Unit) =
        object : SourceFile {
            override val size = video.size.toLong()

            override fun read(position: Long, dst: ByteBuffer): Int {
                if (position >= size) return -1
                onRead()
                val n = minOf(dst.remaining().toLong(), size - position).toInt()
                dst.put(video, position.toInt(), n)
                return n
            }

            override fun close() = Unit
        }

    private val interruptible =
        original {
            try {
                Thread.sleep(100)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw SourceException(SourceError.Offline, "Stopped while waiting", InterruptedIOException())
            }
        }

    private val frames = VideoFrames(InstrumentationRegistry.getInstrumentation().targetContext)

    @Test
    fun aVideoWithItsIndexAtTheEndGivesAFrameWhenThePlayerCancelsAReadInFlight() {
        assertIs<VideoFrames.Result.Frame>(frames.frame(interruptible, 512))
    }

    @Test
    fun aStalledReadIsAFailureOfTheSource() {
        val stalled =
            original { throw SourceException(SourceError.ReadFailed, "stalled", SocketTimeoutException()) }

        val result = frames.frame(stalled, 512)

        assertEquals(SourceError.ReadFailed, assertIs<VideoFrames.Result.SourceFailed>(result).failure.error)
    }
}
