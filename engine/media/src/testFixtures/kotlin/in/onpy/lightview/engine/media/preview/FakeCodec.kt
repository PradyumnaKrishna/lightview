// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.media.preview
import `in`.onpy.lightview.engine.source.SourceException
import java.nio.ByteBuffer

/** Reads the whole original, as a real decode does, and returns a fixed image. */
class FakeCodec : PreviewCodec {
    var decodes = true
    val embeddedInputs = mutableListOf<ByteArray>()
    val previewInputs = mutableListOf<MasterInput.Preview>()

    /** Run as each thumbnail is made, before it is recorded. */
    var onThumbnail: () -> Unit = {}

    override fun master(input: MasterInput): MasterResult {
        if (input is MasterInput.Preview) {
            previewInputs += input
            return MasterResult.Encoded(EncodedImage(ByteArray(100), 1440, 1080))
        }
        val file = (input as MasterInput.Original).file
        val buffer = ByteBuffer.allocate(file.size.toInt())
        try {
            while (buffer.hasRemaining() && file.read(buffer.position().toLong(), buffer) > 0) Unit
        } catch (e: SourceException) {
            return MasterResult.SourceFailed(e.error)
        }
        if (!decodes) return MasterResult.Undecodable("No frame")
        return MasterResult.Encoded(EncodedImage(ByteArray(100), 1440, 1080))
    }

    override fun thumbnail(input: ThumbnailInput): ThumbnailResult {
        onThumbnail()
        if (input is ThumbnailInput.Embedded) embeddedInputs += input.bytes
        return ThumbnailResult.Encoded(EncodedImage(ByteArray(10), 320, 240))
    }
}
