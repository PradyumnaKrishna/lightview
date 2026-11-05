// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.host

import android.content.Context
import android.content.Intent
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import `in`.onpy.lightview.engine.android.LightViewEngine
import `in`.onpy.lightview.engine.android.OpenResult
import `in`.onpy.lightview.engine.android.OriginalResult
import `in`.onpy.lightview.engine.android.SaveResult
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.host.viewer.CountMessage
import `in`.onpy.lightview.host.viewer.NotOpenedMessage
import `in`.onpy.lightview.host.viewer.NotOpenedReason
import `in`.onpy.lightview.host.viewer.OpenedMessage
import `in`.onpy.lightview.host.viewer.OpenedPhotoMessage
import `in`.onpy.lightview.host.viewer.OpenedVideoMessage
import `in`.onpy.lightview.host.viewer.ViewerApi
import java.io.File

/**
 * The viewer over contract v2: opening items, their originals, saving and sharing, all
 * as the user's reads ([OwnerReads] runs on IO).
 *
 * Shared files reach other apps through [FileProvider], from `cache/shared`, where the
 * engine puts each share in a folder of its own.
 *
 * @param show starts the share sheet.
 */
internal class ViewerHost(
    private val engine: () -> LightViewEngine,
    private val context: Context,
    private val show: (Intent) -> Boolean,
) : ViewerApi {
    override suspend fun open(itemId: String): OpenedMessage =
        when (val opened = engine().reads.open(itemId)) {
            is OpenResult.Photo -> OpenedPhotoMessage(opened.masterPath, opened.width.toLong(), opened.height.toLong())
            is OpenResult.Video -> OpenedVideoMessage(opened.uri, opened.posterPath)
            OpenResult.WaitingForWifi -> NotOpenedMessage(NotOpenedReason.WAITING_FOR_WIFI)
            is OpenResult.Undecodable -> NotOpenedMessage(NotOpenedReason.UNDECODABLE)
            is OpenResult.Unavailable -> NotOpenedMessage(opened.error.toReason())
            OpenResult.Gone -> NotOpenedMessage(NotOpenedReason.GONE)
        }

    override suspend fun viewOriginal(itemId: String): OpenedMessage =
        when (val original = engine().reads.viewOriginal(itemId)) {
            is OriginalResult.Ready -> {
                OpenedPhotoMessage(
                    original.path,
                    original.width.toLong(),
                    original.height.toLong(),
                )
            }

            OriginalResult.WaitingForWifi -> {
                NotOpenedMessage(NotOpenedReason.WAITING_FOR_WIFI)
            }

            is OriginalResult.Undecodable -> {
                NotOpenedMessage(NotOpenedReason.UNDECODABLE)
            }

            is OriginalResult.Unavailable -> {
                NotOpenedMessage(original.error.toReason())
            }

            OriginalResult.Gone -> {
                NotOpenedMessage(NotOpenedReason.GONE)
            }
        }

    override suspend fun save(itemIds: List<String>): CountMessage {
        val saved = itemIds.count { engine().reads.saveOriginal(it) is SaveResult.Saved }
        return CountMessage(saved.toLong(), (itemIds.size - saved).toLong())
    }

    override suspend fun share(itemIds: List<String>, originals: Boolean): CountMessage {
        val files =
            if (originals) {
                engine().reads.shareOriginals(itemIds).mapNotNull { (it as? SaveResult.Saved)?.where?.let(::File) }
            } else {
                engine().reads.sharePreviews(itemIds).mapNotNull { it?.let(::File) }
            }
        if (files.isNotEmpty()) show(shareIntent(files))
        return CountMessage(files.size.toLong(), (itemIds.size - files.size).toLong())
    }

    private fun shareIntent(files: List<File>): Intent {
        val uris = files.map { FileProvider.getUriForFile(context, "${context.packageName}.files", it) }
        val send =
            if (uris.size == 1) {
                Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.single())
            } else {
                Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            }
        // Receivers filter on the type: the files' own when they agree, else their family.
        val types =
            files
                .map {
                    MimeTypeMap.getSingleton().getMimeTypeFromExtension(it.extension.lowercase()) ?: "*/*"
                }.distinct()
        send.type =
            types.singleOrNull() ?: types
                .map { it.substringBefore('/') }
                .distinct()
                .singleOrNull()
                ?.let { "$it/*" }
                ?: "*/*"
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return Intent.createChooser(send, null)
    }

    // The user acts differently on each: signs in again, or waits for the next check.
    private fun SourceError.toReason() =
        when (this) {
            SourceError.AuthExpired, SourceError.PermissionRevoked -> NotOpenedReason.NO_ACCESS
            SourceError.NotFound -> NotOpenedReason.GONE
            else -> NotOpenedReason.UNAVAILABLE
        }
}
