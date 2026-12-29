// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.browse

import `in`.onpy.lightview.engine.source.Cause
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.SourceError
import java.io.File

class OriginalFile(
    val assetId: String,
    val name: String,
    val contentKey: String,
    val locator: String,
    val source: MediaSource,
    /** Null for anything but a motion photo. */
    val stillBytes: Long? = null,
    val size: Long = 0,
)

sealed interface ViewResult {
    data class Ready(val file: File, val size: Pair<Int, Int>) : ViewResult

    data class Unavailable(val error: SourceError) : ViewResult

    data class Undecodable(val reason: String) : ViewResult

    /** The original or its view couldn't be written to the cache. */
    data class Failed(val cause: Cause) : ViewResult
}

sealed interface ItemExport {
    data class Done(val path: String) : ItemExport

    /** The phone's own file, shared from where it is and never copied. */
    data class OnPhone(val uri: String, val name: String) : ItemExport

    data object Hidden : ItemExport

    data object Gone : ItemExport

    data object WaitingForWifi : ItemExport

    data object NoPreview : ItemExport

    data class Failed(val cause: Cause) : ItemExport
}

sealed interface OriginalResult {
    data class Ready(val path: String, val width: Int, val height: Int) : OriginalResult

    data class Unavailable(val error: SourceError) : OriginalResult

    data class Undecodable(val reason: String) : OriginalResult

    data class Failed(val cause: Cause) : OriginalResult

    data object Gone : OriginalResult

    data object WaitingForWifi : OriginalResult

    data object Stopped : OriginalResult
}

data class ExportRun(val results: List<ItemExport>, val stopped: Boolean = false)

/**
 * A phone file as Android shows it, upright. [path] opens for any app allowed to read the phone's photos; it is null for
 * a file in the trash, which Android opens by path only for the app that made it.
 */
data class PhoneShown(val path: String?, val width: Int, val height: Int, val video: Boolean)
