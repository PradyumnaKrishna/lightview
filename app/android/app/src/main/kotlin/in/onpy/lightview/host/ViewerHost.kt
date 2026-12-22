// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.host

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import `in`.onpy.lightview.engine.android.media.OwnerDownloads
import `in`.onpy.lightview.engine.browse.ItemExport
import `in`.onpy.lightview.engine.browse.OriginalResult
import `in`.onpy.lightview.engine.browse.timeline.FaceInItem
import `in`.onpy.lightview.engine.browse.viewer.ItemDetails
import `in`.onpy.lightview.engine.browse.viewer.OpenResult
import `in`.onpy.lightview.engine.media.tags.UnreadableCause
import `in`.onpy.lightview.engine.source.Cause
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.host.viewer.ExportMessage
import `in`.onpy.lightview.host.viewer.ExportProgressMessage
import `in`.onpy.lightview.host.viewer.ExportProgressStreamHandler
import `in`.onpy.lightview.host.viewer.ItemDetailsMessage
import `in`.onpy.lightview.host.viewer.ItemFaceMessage
import `in`.onpy.lightview.host.viewer.NotExportedMessage
import `in`.onpy.lightview.host.viewer.NotOpenedMessage
import `in`.onpy.lightview.host.viewer.NotOpenedReason
import `in`.onpy.lightview.host.viewer.OpenedMessage
import `in`.onpy.lightview.host.viewer.OpenedPhotoMessage
import `in`.onpy.lightview.host.viewer.OpenedVideoMessage
import `in`.onpy.lightview.host.viewer.PigeonEventSink
import `in`.onpy.lightview.host.viewer.UnreadableCauseMessage
import `in`.onpy.lightview.host.viewer.ViewerApi
import `in`.onpy.lightview.host.viewer.ViewerItemMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.File
import java.time.ZoneOffset

/** Every read here counts as the user's own. Shares reach other apps through [FileProvider], from `cache/shared`. */
internal class ViewerHost(
    private val scope: CoroutineScope,
    private val engine: EngineCalls,
    private val context: Context,
    private val show: (Intent) -> Boolean,
) : ViewerApi {
    override suspend fun open(itemId: String, fetch: Boolean): ViewerItemMessage =
        engine {
            ViewerItemMessage(
                opened = viewer.open(itemId, fetch).toMessage(),
                details = viewer.details(itemId)?.toMessage(),
                faces = viewer.faces(itemId)?.map { it.toMessage() },
            )
        }

    override suspend fun viewOriginal(itemId: String): OpenedMessage =
        when (val original = engine { viewer.original(itemId) }) {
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

            is OriginalResult.Failed -> {
                NotOpenedMessage(NotOpenedReason.UNAVAILABLE)
            }

            OriginalResult.Gone -> {
                NotOpenedMessage(NotOpenedReason.GONE)
            }

            OriginalResult.Stopped -> {
                NotOpenedMessage(NotOpenedReason.STOPPED)
            }
        }

    override suspend fun save(itemIds: List<String>): ExportMessage =
        engine { exports.saveOriginals(itemIds) }.let { it.results.toMessage(cancelled = it.stopped, shared = false) }

    override suspend fun share(itemIds: List<String>, originals: Boolean): ExportMessage {
        val results =
            if (originals) {
                val run = engine { exports.shareOriginals(itemIds) }
                if (run.stopped) return ExportMessage(done = 0, notDone = emptyList(), cancelled = true)
                run.results
            } else {
                engine { exports.sharePreviews(itemIds) }
            }
        val shared =
            results.mapNotNull {
                when (it) {
                    is ItemExport.Done -> {
                        FileProvider.getUriForFile(context, "${context.packageName}.files", File(it.path)) to
                            mimeOf(it.path)
                    }

                    is ItemExport.OnPhone -> {
                        Uri.parse(it.uri) to mimeOf(it.name)
                    }

                    else -> {
                        null
                    }
                }
            }
        if (shared.isNotEmpty()) show(shareIntent(shared))
        return results.toMessage(cancelled = false, shared = true)
    }

    override fun cancelExport() {
        scope.launch { engine { downloads.stopExport() } }
    }

    /** A phone item is shared from where it is, but never saved: it is already on the phone. */
    private fun List<ItemExport>.toMessage(cancelled: Boolean, shared: Boolean) =
        ExportMessage(
            done = count { it is ItemExport.Done || (shared && it is ItemExport.OnPhone) }.toLong(),
            notDone = mapNotNull { if (shared && it is ItemExport.OnPhone) null else it.notExported() },
            cancelled = cancelled,
        )

    private fun ItemExport.notExported(): NotExportedMessage? =
        when (this) {
            is ItemExport.Done -> {
                null
            }

            is ItemExport.OnPhone -> {
                NotExportedMessage.ON_PHONE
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

    private fun shareIntent(files: List<Pair<Uri, String?>>): Intent {
        val uris = files.map { it.first }
        val send =
            if (uris.size == 1) {
                Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.single())
            } else {
                Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            }
        // Receivers filter on the type: the files' own when they agree, else their family.
        val types = files.map { it.second ?: "*/*" }.distinct()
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
}

internal class ExportProgressHost(scope: CoroutineScope, private val engine: EngineCalls) :
    ExportProgressStreamHandler() {
    private val streaming = Streaming(scope)

    override fun onListen(p0: Any?, sink: PigeonEventSink<ExportProgressMessage>) =
        streaming.start({
            engine { downloads.exports }.filterNotNull().map {
                ExportProgressMessage(
                    saving = it.kind == OwnerDownloads.Kind.Save,
                    file = it.file.toLong(),
                    files = it.files.toLong(),
                    bytes = it.bytes,
                    totalBytes = it.totalBytes,
                )
            }
        }, sink::success, sink::error)

    override fun onCancel(p0: Any?) = streaming.stop()
}

private fun OpenResult.toMessage(): OpenedMessage =
    when (this) {
        is OpenResult.Photo -> {
            OpenedPhotoMessage(
                path = masterPath,
                width = width.toLong(),
                height = height.toLong(),
                motionUri = motionClipUri,
                originalBytes = originalBytes,
            )
        }

        is OpenResult.Video -> {
            OpenedVideoMessage(uri, posterPath)
        }

        OpenResult.WaitingForWifi -> {
            NotOpenedMessage(NotOpenedReason.WAITING_FOR_WIFI)
        }

        is OpenResult.Undecodable -> {
            NotOpenedMessage(NotOpenedReason.UNDECODABLE)
        }

        is OpenResult.Unavailable -> {
            NotOpenedMessage(error.toReason())
        }

        OpenResult.Gone -> {
            NotOpenedMessage(NotOpenedReason.GONE)
        }

        OpenResult.NotKept -> {
            NotOpenedMessage(NotOpenedReason.NOT_KEPT)
        }

        OpenResult.TooLarge -> {
            NotOpenedMessage(NotOpenedReason.TOO_LARGE)
        }

        OpenResult.NoPhoneAccess -> {
            NotOpenedMessage(NotOpenedReason.PHONE_NO_ACCESS)
        }
    }

private fun ItemDetails.toMessage() =
    ItemDetailsMessage(
        name = item.name,
        folderId = sourceId,
        folderPath = folderPath,
        sizeBytes = sizeBytes,
        mimeType = mimeType,
        isVideo = item.isVideo,
        takenAt =
            item.localDateTime
                .toInstant(ZoneOffset.UTC)
                .toEpochMilli(),
        utcOffsetMinutes = utcOffsetMinutes,
        dateFromFile = dateFromFile,
        width = item.shownWidth,
        height = item.shownHeight,
        rotated = item.turned,
        durationMs = item.durationMs,
        camera = camera,
        lens = lens,
        fNumber = fNumber,
        exposureTime = exposureTime,
        iso = iso,
        focalLength = focalLength,
        city = city,
        region = region,
        country = country,
        placeId = placeId,
        latitude = latitude,
        longitude = longitude,
        description = description,
        rating = rating,
        isMotionPhoto = item.isMotionPhoto,
        isLivePhoto = item.isLivePhoto,
        burstId = burstId,
        unreadable =
            when (unreadable) {
                UnreadableCause.HeadersTooLarge -> UnreadableCauseMessage.HEADERS_TOO_LARGE
                UnreadableCause.UnknownFormat -> UnreadableCauseMessage.UNKNOWN_FORMAT
                UnreadableCause.Damaged -> UnreadableCauseMessage.DAMAGED
                null -> null
            },
        isFavorite = item.isFavorite,
        isArchived = isArchived,
        isHidden = isHidden,
        markable = item.markable,
        onPhone = item.onPhone,
    )

private fun FaceInItem.toMessage() =
    ItemFaceMessage(face.key, face.x0, face.y0, face.x1, face.y1, personId, name, atBack)

private fun mimeOf(name: String) = MimeTypeMap.getSingleton().getMimeTypeFromExtension(File(name).extension.lowercase())

// The user acts differently on each: signs in again, or waits for the next check.
private fun SourceError.toReason() =
    when (this) {
        SourceError.AuthExpired, SourceError.PermissionRevoked -> NotOpenedReason.NO_ACCESS
        SourceError.NotFound -> NotOpenedReason.GONE
        else -> NotOpenedReason.UNAVAILABLE
    }
