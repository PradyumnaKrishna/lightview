// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.host

import android.content.Context
import android.content.Intent
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import `in`.onpy.lightview.engine.android.ItemExport
import `in`.onpy.lightview.engine.android.LightViewEngine
import `in`.onpy.lightview.engine.android.OpenResult
import `in`.onpy.lightview.engine.android.OriginalResult
import `in`.onpy.lightview.engine.android.OwnerDownloads
import `in`.onpy.lightview.engine.metadata.UnreadableCause
import `in`.onpy.lightview.engine.source.Cause
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.host.viewer.ExportMessage
import `in`.onpy.lightview.host.viewer.ExportProgressMessage
import `in`.onpy.lightview.host.viewer.ExportProgressStreamHandler
import `in`.onpy.lightview.host.viewer.ItemDetailsMessage
import `in`.onpy.lightview.host.viewer.NotExportedMessage
import `in`.onpy.lightview.host.viewer.NotOpenedMessage
import `in`.onpy.lightview.host.viewer.NotOpenedReason
import `in`.onpy.lightview.host.viewer.OpenedMessage
import `in`.onpy.lightview.host.viewer.OpenedPhotoMessage
import `in`.onpy.lightview.host.viewer.OpenedVideoMessage
import `in`.onpy.lightview.host.viewer.PigeonEventSink
import `in`.onpy.lightview.host.viewer.UnreadableCauseMessage
import `in`.onpy.lightview.host.viewer.ViewerApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import java.io.File
import java.time.ZoneOffset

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
            is OpenResult.Photo -> {
                OpenedPhotoMessage(
                    path = opened.masterPath,
                    width = opened.width.toLong(),
                    height = opened.height.toLong(),
                    motionUri = opened.motionClipUri,
                    originalBytes = opened.originalBytes,
                )
            }

            is OpenResult.Video -> {
                OpenedVideoMessage(opened.uri, opened.posterPath)
            }

            OpenResult.WaitingForWifi -> {
                NotOpenedMessage(NotOpenedReason.WAITING_FOR_WIFI)
            }

            is OpenResult.Undecodable -> {
                NotOpenedMessage(NotOpenedReason.UNDECODABLE)
            }

            is OpenResult.Unavailable -> {
                NotOpenedMessage(opened.error.toReason())
            }

            OpenResult.Gone -> {
                NotOpenedMessage(NotOpenedReason.GONE)
            }
        }

    override suspend fun viewOriginal(itemId: String): OpenedMessage =
        when (val original = engine().reads.viewOriginal(itemId)) {
            is OriginalResult.Ready -> {
                OpenedPhotoMessage(original.path, original.width.toLong(), original.height.toLong(), originalBytes = 0)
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

            OriginalResult.Stopped -> {
                NotOpenedMessage(NotOpenedReason.STOPPED)
            }
        }

    override suspend fun save(itemIds: List<String>): ExportMessage =
        engine().reads.saveOriginals(itemIds).let { it.results.toMessage(cancelled = it.stopped) }

    override suspend fun share(itemIds: List<String>, originals: Boolean): ExportMessage {
        val results =
            if (originals) {
                val run = engine().reads.shareOriginals(itemIds)
                if (run.stopped) return ExportMessage(done = 0, notDone = emptyList(), cancelled = true)
                run.results
            } else {
                engine().reads.sharePreviews(itemIds)
            }
        val files = results.mapNotNull { (it as? ItemExport.Done)?.path?.let(::File) }
        if (files.isNotEmpty()) show(shareIntent(files))
        return results.toMessage(cancelled = false)
    }

    override fun cancelExport() = engine().downloads.stopExport()

    override suspend fun details(itemId: String): ItemDetailsMessage? =
        engine().library.details(itemId)?.let { d ->
            ItemDetailsMessage(
                name = d.item.name,
                folderPath = d.folderPath,
                sizeBytes = d.sizeBytes,
                mimeType = d.mimeType,
                isVideo = d.item.isVideo,
                takenAt =
                    d.item.localDateTime
                        .toInstant(ZoneOffset.UTC)
                        .toEpochMilli(),
                utcOffsetMinutes = d.utcOffsetMinutes,
                dateFromFile = d.dateFromFile,
                width = d.item.shownWidth,
                height = d.item.shownHeight,
                rotated = d.item.turned,
                durationMs = d.item.durationMs,
                camera = d.camera,
                lens = d.lens,
                fNumber = d.fNumber,
                exposureTime = d.exposureTime,
                iso = d.iso,
                focalLength = d.focalLength,
                city = d.city,
                region = d.region,
                country = d.country,
                latitude = d.latitude,
                longitude = d.longitude,
                description = d.description,
                rating = d.rating,
                isMotionPhoto = d.item.isMotionPhoto,
                isLivePhoto = d.item.isLivePhoto,
                burstId = d.burstId,
                unreadable =
                    when (d.unreadable) {
                        UnreadableCause.HeadersTooLarge -> UnreadableCauseMessage.HEADERS_TOO_LARGE
                        UnreadableCause.UnknownFormat -> UnreadableCauseMessage.UNKNOWN_FORMAT
                        UnreadableCause.Damaged -> UnreadableCauseMessage.DAMAGED
                        null -> null
                    },
                isFavorite = d.item.isFavorite,
                isArchived = d.isArchived,
                isHidden = d.isHidden,
                markable = d.item.markable,
            )
        }

    private fun List<ItemExport>.toMessage(cancelled: Boolean) =
        ExportMessage(
            done = count { it is ItemExport.Done }.toLong(),
            notDone = mapNotNull { it.notExported() },
            cancelled = cancelled,
        )

    private fun ItemExport.notExported(): NotExportedMessage? =
        when (this) {
            is ItemExport.Done -> {
                null
            }

            ItemExport.Hidden -> {
                NotExportedMessage.HIDDEN
            }

            ItemExport.Gone -> {
                NotExportedMessage.GONE
            }

            ItemExport.WaitingForWifi -> {
                NotExportedMessage.WAITING_FOR_WIFI
            }

            ItemExport.NoPreview -> {
                NotExportedMessage.NO_PREVIEW
            }

            is ItemExport.Failed -> {
                when (cause) {
                    Cause.Offline -> NotExportedMessage.OFFLINE
                    Cause.SignedOut -> NotExportedMessage.SIGNED_OUT
                    Cause.NoPermission -> NotExportedMessage.NO_PERMISSION
                    Cause.NoSpace -> NotExportedMessage.NO_SPACE
                    Cause.Unreadable -> NotExportedMessage.UNREADABLE
                    Cause.Unknown -> NotExportedMessage.UNKNOWN
                }
            }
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

/** The share or save of originals under way, pushed as it moves, over contract v2. */
internal class ExportProgressHost(scope: CoroutineScope, private val engine: () -> LightViewEngine) :
    ExportProgressStreamHandler() {
    private val streaming = Streaming(scope)

    override fun onListen(p0: Any?, sink: PigeonEventSink<ExportProgressMessage>) =
        streaming.start({
            engine().downloads.exports.filterNotNull().map {
                ExportProgressMessage(
                    saving = it.kind == OwnerDownloads.Kind.Save,
                    file = it.file.toLong(),
                    files = it.files.toLong(),
                    bytes = it.bytes,
                    totalBytes = it.totalBytes,
                )
            }
        }, sink::success) { sink.error("engine", it.message, null) }

    override fun onCancel(p0: Any?) = streaming.stop()
}
