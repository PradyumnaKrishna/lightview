// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.media

import android.content.Context
import `in`.onpy.lightview.engine.android.phone.PhoneMediaStore
import `in`.onpy.lightview.engine.browse.BrowsePorts
import `in`.onpy.lightview.engine.browse.DownloadNotices
import `in`.onpy.lightview.engine.browse.DownloadTracker
import `in`.onpy.lightview.engine.browse.ExportRun
import `in`.onpy.lightview.engine.browse.OriginalResult
import `in`.onpy.lightview.engine.browse.PhoneDisplay
import `in`.onpy.lightview.engine.browse.PhoneShown
import `in`.onpy.lightview.engine.browse.Players

internal fun androidBrowse(
    context: Context,
    store: PhoneMediaStore,
    originals: Originals,
    downloads: OwnerDownloads,
): BrowsePorts =
    BrowsePorts(
        display =
            object : PhoneDisplay {
                override fun thumbnail(id: Long, side: Int, orientation: Int?, frontCamera: Boolean): ByteArray? =
                    store.thumbnail(id, side, orientation, frontCamera)

                override fun shown(id: Long): PhoneShown? = store.shown(id)

                override fun link(id: Long): String = store.uri(id).toString()
            },
        originals = originals,
        players =
            object : Players {
                override fun assetLink(assetId: String): String =
                    MediaContentProvider.assetUri(context, assetId).toString()

                override fun motionLink(assetId: String): String =
                    MediaContentProvider.motionUri(context, assetId).toString()

                override fun plays(width: Int, height: Int): Boolean = HardwareVideo.plays(width, height)
            },
        downloads =
            object : DownloadNotices {
                override suspend fun original(bytes: Long, read: suspend (DownloadTracker) -> OriginalResult) =
                    downloads.run(
                        OwnerDownloads.Kind.View,
                        files = 1,
                        totalBytes = bytes,
                        stopped = { null },
                        ending = { it?.ending(context) },
                        block = read,
                    )

                override suspend fun save(
                    files: Int,
                    bytes: Long,
                    videos: Boolean,
                    read: suspend (DownloadTracker) -> ExportRun,
                ) = export(OwnerDownloads.Kind.Save, files, bytes, videos, read)

                override suspend fun share(
                    files: Int,
                    bytes: Long,
                    videos: Boolean,
                    read: suspend (DownloadTracker) -> ExportRun,
                ) = export(OwnerDownloads.Kind.Share, files, bytes, videos, read)

                private suspend fun export(
                    kind: OwnerDownloads.Kind,
                    files: Int,
                    bytes: Long,
                    videos: Boolean,
                    read: suspend (DownloadTracker) -> ExportRun,
                ) = downloads.run(
                    kind,
                    files = files,
                    totalBytes = bytes,
                    stopped = { null },
                    ending = { it?.ending(context, files, saved = kind == OwnerDownloads.Kind.Save, videos) },
                    videos = videos,
                    block = read,
                )
            },
    )
