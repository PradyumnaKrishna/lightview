// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.host

import `in`.onpy.lightview.engine.android.LightViewEngine
import `in`.onpy.lightview.engine.android.OpenResult
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.host.viewer.NotOpenedMessage
import `in`.onpy.lightview.host.viewer.NotOpenedReason
import `in`.onpy.lightview.host.viewer.OpenedMessage
import `in`.onpy.lightview.host.viewer.OpenedPhotoMessage
import `in`.onpy.lightview.host.viewer.OpenedVideoMessage
import `in`.onpy.lightview.host.viewer.ViewerApi

/** The viewer over contract v2: opening an item, as the user's read ([OwnerReads] runs on IO). */
internal class ViewerHost(private val engine: () -> LightViewEngine) : ViewerApi {
    override suspend fun open(itemId: String): OpenedMessage =
        when (val opened = engine().reads.open(itemId)) {
            is OpenResult.Photo -> OpenedPhotoMessage(opened.masterPath, opened.width.toLong(), opened.height.toLong())
            is OpenResult.Video -> OpenedVideoMessage(opened.uri, opened.posterPath)
            OpenResult.WaitingForWifi -> NotOpenedMessage(NotOpenedReason.WAITING_FOR_WIFI)
            is OpenResult.Undecodable -> NotOpenedMessage(NotOpenedReason.UNDECODABLE)
            is OpenResult.Unavailable -> NotOpenedMessage(opened.error.toReason())
            OpenResult.Gone -> NotOpenedMessage(NotOpenedReason.GONE)
        }

    // The user acts differently on each: signs in again, or waits for the next check.
    private fun SourceError.toReason() =
        when (this) {
            SourceError.AuthExpired, SourceError.PermissionRevoked -> NotOpenedReason.NO_ACCESS
            SourceError.NotFound -> NotOpenedReason.GONE
            else -> NotOpenedReason.UNAVAILABLE
        }
}
