// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.preview

import `in`.onpy.lightview.engine.source.MediaKind
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceFile

/**
 * What previews look like, and the versions that say when they must be redone.
 *
 * - [MASTER_VERSION] is a **re-fetch** version: masters are made from originals, so a
 *   change means downloading again. Never bumped silently; an older master stays in
 *   use until a deliberate, budgeted re-fetch replaces it.
 * - [THUMB_VERSION] is a **local-rebuild** version: thumbnails come from masters or
 *   kept embedded previews, so bumping it costs no download.
 */
object Previews {
    const val MASTER_VERSION = 1L
    const val THUMB_VERSION = 1L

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
