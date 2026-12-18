// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.media

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import `in`.onpy.lightview.engine.android.engine

/**
 * Whether this phone's hardware decodes a video's size. Software decoders also accept 4K, but on a phone
 * they can't keep up, so a video larger than every hardware decoder takes is one the phone can't play.
 */
internal object HardwareVideo {
    private val decoders: List<MediaCodecInfo.VideoCapabilities> by lazy {
        MediaCodecList(MediaCodecList.REGULAR_CODECS)
            .codecInfos
            .filter { !it.isEncoder && it.isHardwareAccelerated }
            .flatMap { info ->
                info.supportedTypes
                    .filter { it.startsWith("video/") }
                    .mapNotNull { info.getCapabilitiesForType(it).videoCapabilities }
            }
    }

    /** True when the size isn't known, so a video is never refused on a guess. */
    fun plays(width: Int, height: Int): Boolean =
        width <= 0 || height <= 0 ||
            decoders.any { it.isSizeSupported(width, height) || it.isSizeSupported(height, width) }
}
