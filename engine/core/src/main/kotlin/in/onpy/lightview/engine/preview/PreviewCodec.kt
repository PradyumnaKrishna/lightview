// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.preview

import `in`.onpy.lightview.engine.source.MediaKind
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceFile

/**
 * [MASTER_VERSION] means downloading again, so it is never bumped silently. [THUMB_VERSION]
 * rebuilds locally. [DECODER_VERSION] retries only failed originals, within the daily budget.
 */
object Previews {
    const val MASTER_VERSION = 1L
    const val THUMB_VERSION = 1L
    const val DECODER_VERSION = 2L

    /** Never upscaled. */
    const val MASTER_LONG_EDGE = 1440
    const val MASTER_QUALITY = 80

    const val THUMB_SHORT_EDGE = 320
    const val THUMB_MAX_LONG_EDGE = 960
    const val THUMB_QUALITY = 75
}

class EncodedImage(val bytes: ByteArray, val width: Int, val height: Int)

sealed interface MasterInput {
    class Original(val file: SourceFile, val kind: MediaKind) : MasterInput

    /** Stored unrotated and without EXIF of its own, so [orientation] is applied. */
    class Preview(val jpeg: ByteArray, val orientation: Int?) : MasterInput
}

sealed interface MasterResult {
    class Encoded(val image: EncodedImage) : MasterResult

    /** Final for this master version. */
    data class Undecodable(val reason: String) : MasterResult

    data class SourceFailed(val error: SourceError, val detail: String? = null) : MasterResult
}

sealed interface ThumbnailInput {
    class Master(val webp: ByteArray) : ThumbnailInput

    /** EXIF thumbnails are stored unrotated, so [orientation] is applied; HEIF items carry their own rotation. */
    class Embedded(val preview: EmbeddedPreview, val bytes: ByteArray, val orientation: Int?) : ThumbnailInput
}

sealed interface ThumbnailResult {
    class Encoded(val image: EncodedImage, val thumbHash: ByteArray) : ThumbnailResult

    data class Undecodable(val reason: String) : ThumbnailResult
}

/**
 * Implementations decode straight to the target size, run one heavy decode at a time, and let a
 * source failure seen while decoding win over whatever the decoder then reports.
 */
interface PreviewCodec {
    fun master(input: MasterInput): MasterResult

    /** Renders a grid thumbnail per [Previews], with its ThumbHash. */
    fun thumbnail(input: ThumbnailInput): ThumbnailResult
}
