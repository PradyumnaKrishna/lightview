// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.media

import android.content.Context
import android.webkit.MimeTypeMap
import `in`.onpy.lightview.engine.android.backup.read
import `in`.onpy.lightview.engine.android.engine
import `in`.onpy.lightview.engine.android.media.MediaContentProvider
import `in`.onpy.lightview.engine.android.phone.PhoneMediaStore
import `in`.onpy.lightview.engine.catalog.db.Asset_content
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.data.kept.KeptStore
import `in`.onpy.lightview.engine.data.kept.PreviewFiles
import `in`.onpy.lightview.engine.library.previews.OpenedMaster
import `in`.onpy.lightview.engine.library.previews.PreviewProcessor
import `in`.onpy.lightview.engine.source.MediaKind
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.time.Duration
import kotlin.math.roundToInt

class OwnerReads internal constructor(
    private val context: Context,
    private val database: CatalogDatabase,
    private val kept: KeptStore,
    private val files: PreviewFiles,
    private val previews: PreviewProcessor,
    private val originals: Originals,
    private val downloads: OwnerDownloads,
    private val source: (sourceId: Long) -> MediaSource,
    private val phone: PhoneMediaStore,
    private val onPhone: (sourceId: Long) -> Boolean,
    private val openedOnMobile: () -> Boolean,
    private val isMetered: () -> Boolean,
) {
    // Background work yields to reads the user waits for before each next file: every read shares
    // one Drive rate limit, so a photo opened mid-backfill would otherwise wait in line.
    private val waiting = MutableStateFlow(0)

    private suspend fun <T> ownerRead(read: suspend () -> T): T {
        waiting.update { it + 1 }
        try {
            return read()
        } finally {
            waiting.update { it - 1 }
        }
    }

    suspend fun awaitIdle() {
        withTimeoutOrNull(OWNER_YIELD) { waiting.first { it == 0 } }
    }

    // Without fetch nothing is read, so background work doesn't wait for photos the viewer readies.
    suspend fun open(assetId: String, fetch: Boolean = true): OpenResult =
        if (fetch) ownerRead { openNow(assetId, fetch = true) } else openNow(assetId, fetch = false)

    private suspend fun openNow(assetId: String, fetch: Boolean): OpenResult =
        withContext(Dispatchers.IO) {
            val content =
                database.previewQueries.contentOf(assetId).executeAsOneOrNull()
                    ?: return@withContext OpenResult.Gone
            if (onPhone(content.source_id)) return@withContext openOnPhone(assetId, content)
            // With opened photos not allowed on mobile data, playing would stream the original, and a
            // photo without a kept master would be downloaded now.
            val video = content.kind == MediaKind.Video
            if (video && !playable(assetId)) return@withContext OpenResult.TooLarge
            if (!fetch && !video && !files.master(content.content_key).isFile) return@withContext OpenResult.NotKept
            val noMobileData = noMobileData()
            if (noMobileData && (video || !files.master(content.content_key).isFile)) {
                return@withContext OpenResult.WaitingForWifi
            }
            if (video) {
                val poster = kept.master(content.content_key)
                return@withContext OpenResult.Video(
                    uri = MediaContentProvider.assetUri(context, assetId).toString(),
                    posterPath =
                        files.master(content.content_key).takeIf { poster?.failure == null && it.isFile }?.path,
                )
            }
            val master =
                if (fetch) {
                    previews.openMaster(content, source(content.source_id))
                } else {
                    previews.keptMaster(content.content_key) ?: return@withContext OpenResult.NotKept
                }
            when (master) {
                is OpenedMaster.Ready -> {
                    OpenResult.Photo(
                        masterPath = master.file.path,
                        width = master.width,
                        height = master.height,
                        motionClipUri = if (noMobileData) null else motionClipOf(assetId, content.motion_video_length),
                        originalBytes = content.motion_video_length?.let { content.size - it } ?: content.size,
                    )
                }

                is OpenedMaster.Undecodable -> {
                    OpenResult.Undecodable(master.reason)
                }

                is OpenedMaster.SourceFailed -> {
                    OpenResult.Unavailable(master.error)
                }
            }
        }

    /** Nothing is fetched or kept: Android's own file is shown, decoded no larger than [PHONE_VIEW_SIDE]. */
    private fun openOnPhone(assetId: String, content: Asset_content): OpenResult {
        val id = content.locator.toLong()
        val shown =
            try {
                phone.shown(id)
            } catch (_: SourceException) {
                return OpenResult.NoPhoneAccess
            } ?: return OpenResult.Gone
        if (content.kind == MediaKind.Video) {
            return if (HardwareVideo.plays(shown.width, shown.height)) {
                OpenResult.Video(phone.uri(id).toString(), posterPath = null)
            } else {
                OpenResult.TooLarge
            }
        }
        val scale = PHONE_VIEW_SIDE.toDouble() / maxOf(shown.width, shown.height, PHONE_VIEW_SIDE)
        return OpenResult.Photo(
            masterPath = shown.path,
            width = (shown.width * scale).roundToInt(),
            height = (shown.height * scale).roundToInt(),
            motionClipUri = motionClipOf(assetId, content.motion_video_length),
            originalBytes = 0,
        )
    }

    private fun onPhone(content: Asset_content): ItemExport.OnPhone? =
        if (onPhone(content.source_id)) {
            ItemExport.OnPhone(
                phone.uri(content.locator.toLong()).toString(),
                MimeTypeMap.getSingleton().getMimeTypeFromExtension(
                    content.name.substringAfterLast('.', "").lowercase(),
                ),
            )
        } else {
            null
        }

    private fun playable(assetId: String): Boolean {
        val row = database.browseQueries.details(assetId).executeAsOneOrNull() ?: return true
        return HardwareVideo.plays(row.width?.toInt() ?: 0, row.height?.toInt() ?: 0)
    }

    private fun motionClipOf(assetId: String, motionVideoLength: Long?): String? =
        when {
            motionVideoLength != null -> {
                MediaContentProvider.motionUri(context, assetId).toString()
            }

            else -> {
                database.assetMetadataQueries
                    .liveVideoFor(assetId)
                    .executeAsOneOrNull()
                    ?.let { MediaContentProvider.assetUri(context, it).toString() }
            }
        }

    suspend fun viewOriginal(assetId: String): OriginalResult = ownerRead { viewOriginalNow(assetId) }

    private suspend fun viewOriginalNow(assetId: String): OriginalResult =
        withContext(Dispatchers.IO) {
            val content =
                database.previewQueries.contentOf(assetId).executeAsOneOrNull()
                    ?: return@withContext OriginalResult.Gone

            fun result(view: ViewResult) =
                when (view) {
                    is ViewResult.Ready -> OriginalResult.Ready(view.file.path, view.size.first, view.size.second)
                    is ViewResult.Unavailable -> OriginalResult.Unavailable(view.error)
                    is ViewResult.Undecodable -> OriginalResult.Undecodable(view.reason)
                }
            val file = originalFile(content)
            if (originals.hasView(content.content_key)) return@withContext result(originals.view(file))
            if (noMobileData()) return@withContext OriginalResult.WaitingForWifi
            downloads.run(
                OwnerDownloads.Kind.View,
                files = 1,
                totalBytes = file.stillBytes ?: file.size,
                stopped = { OriginalResult.Stopped },
                ending = {
                    when (it) {
                        is OriginalResult.Ready -> OwnerDownloads.Ending("Original ready", failed = false)
                        else -> OwnerDownloads.Ending("Couldn't open the original", failed = true)
                    }
                },
            ) { tracker -> result(originals.view(file, tracker)) }
        }

    suspend fun saveOriginals(assetIds: List<String>): ExportRun =
        ownerRead {
            withContext(Dispatchers.IO) {
                val items = exportable(assetIds)
                if (noMobileData() && items.any { it is Exportable.Found }) {
                    return@withContext ExportRun(assetIds.map { ItemExport.WaitingForWifi })
                }
                val found = items.filterIsInstance<Exportable.Found>().map { it.content }
                downloads.run(
                    OwnerDownloads.Kind.Save,
                    files = found.size,
                    totalBytes = found.sumOf { it.size },
                    stopped = { ExportRun(emptyList(), stopped = true) },
                    ending = { run -> run.ending(found.size, saved = true) },
                ) { tracker ->
                    val saved =
                        found
                            .map { content ->
                                val name = content.name
                                val mime =
                                    MimeTypeMap
                                        .getSingleton()
                                        .getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
                                originals.save(originalFile(content), name, mime, tracker)
                            }.iterator()
                    ExportRun(
                        items.map { if (it is Exportable.Found) saved.next() else (it as Exportable.Refused).why },
                    )
                }
            }
        }

    // Reads nothing from the source, so sharing previews never downloads.
    suspend fun sharePreviews(assetIds: List<String>): List<ItemExport> =
        withContext(Dispatchers.IO) {
            val share = originals.startShare()
            exportable(assetIds).map { found ->
                val content =
                    when (found) {
                        is Exportable.Found -> found.content
                        is Exportable.Refused -> return@map found.why
                    }
                val preview =
                    files
                        .master(content.content_key)
                        .takeIf { content.kind == MediaKind.Image && it.isFile }
                        ?: return@map ItemExport.NoPreview
                try {
                    ItemExport.Done(
                        share.copy(preview, "${content.name.substringBeforeLast('.')}.${preview.extension}").path,
                    )
                } catch (e: IOException) {
                    ItemExport.Failed(e.ownerCause())
                }
            }
        }

    suspend fun shareOriginals(assetIds: List<String>): ExportRun =
        ownerRead {
            withContext(Dispatchers.IO) {
                val items = exportable(assetIds)
                if (noMobileData() && items.any { it is Exportable.Found }) {
                    return@withContext ExportRun(assetIds.map { ItemExport.WaitingForWifi })
                }
                val found = items.filterIsInstance<Exportable.Found>().map { it.content }
                downloads.run(
                    OwnerDownloads.Kind.Share,
                    files = found.size,
                    totalBytes = found.sumOf { it.size },
                    stopped = { ExportRun(emptyList(), stopped = true) },
                    ending = { run -> run.ending(found.size, saved = false) },
                ) { tracker ->
                    val shared = originals.share(found.map { originalFile(it) to it.name }, tracker).iterator()
                    ExportRun(
                        items.map { if (it is Exportable.Found) shared.next() else (it as Exportable.Refused).why },
                    )
                }
            }
        }

    private fun ExportRun.ending(files: Int, saved: Boolean): OwnerDownloads.Ending? {
        val done = results.count { it is ItemExport.Done }
        val verb = if (saved) "saved" else "shared"
        return when {
            files == 0 -> {
                null
            }

            done == files -> {
                if (saved) OwnerDownloads.Ending(savedTitle(done), failed = false) else null
            }

            done == 0 -> {
                OwnerDownloads.Ending(
                    "Couldn't ${if (saved) "save" else "share"} ${plural(files)}",
                    failed = true,
                )
            }

            else -> {
                OwnerDownloads.Ending("${verb.replaceFirstChar(Char::titlecase)} $done of $files photos", failed = true)
            }
        }
    }

    private fun savedTitle(done: Int) =
        if (done == 1) "Saved to Downloads/Light View" else "Saved $done photos to Downloads/Light View"

    private fun plural(files: Int) = if (files == 1) "the photo" else "$files photos"

    private sealed interface Exportable {
        class Found(val content: Asset_content) : Exportable

        class Refused(val why: ItemExport) : Exportable
    }

    private fun exportable(assetIds: List<String>): List<Exportable> {
        val hidden = hiddenAmong(assetIds)
        return assetIds.map { id ->
            when {
                id in hidden -> {
                    Exportable.Refused(ItemExport.Hidden)
                }

                else -> {
                    database.previewQueries
                        .contentOf(id)
                        .executeAsOneOrNull()
                        ?.let { content -> onPhone(content)?.let(Exportable::Refused) ?: Exportable.Found(content) }
                        ?: Exportable.Refused(ItemExport.Gone)
                }
            }
        }
    }

    private fun hiddenAmong(assetIds: List<String>): Set<String> =
        assetIds.chunked(CHUNK).flatMapTo(mutableSetOf()) { database.userMirrorQueries.hiddenAmong(it).executeAsList() }

    private fun originalFile(content: Asset_content) =
        OriginalFile(
            assetId = content.asset_id,
            name = content.name,
            contentKey = content.content_key,
            locator = content.locator,
            source = source(content.source_id),
            stillBytes = content.motion_video_length?.let { content.size - it },
            size = content.size,
        )

    private fun noMobileData() = !openedOnMobile() && isMetered()

    private companion object {
        val OWNER_YIELD = Duration.ofMinutes(1).toMillis()

        /** A phone's original can be 50 MP; at this long side five fit the viewer's image cache. */
        const val PHONE_VIEW_SIDE = 3072

        /** Stays well under SQLite's bound-parameter limit. */
        const val CHUNK = 500
    }
}

sealed interface OriginalResult {
    data class Ready(val path: String, val width: Int, val height: Int) : OriginalResult

    data class Unavailable(val error: SourceError) : OriginalResult

    data class Undecodable(val reason: String) : OriginalResult

    data object Gone : OriginalResult

    data object WaitingForWifi : OriginalResult

    data object Stopped : OriginalResult
}

data class ExportRun(val results: List<ItemExport>, val stopped: Boolean = false)

sealed interface OpenResult {
    data class Photo(
        val masterPath: String,
        val width: Int,
        val height: Int,
        val motionClipUri: String?,
        val originalBytes: Long,
    ) : OpenResult

    data class Video(val uri: String, val posterPath: String?) : OpenResult

    /** Larger than any of this phone's hardware decoders takes. */
    data object TooLarge : OpenResult

    /** The app may no longer read the phone's photos. */
    data object NoPhoneAccess : OpenResult

    data class Undecodable(val reason: String) : OpenResult

    data class Unavailable(val error: SourceError) : OpenResult

    data object Gone : OpenResult

    data object WaitingForWifi : OpenResult

    data object NotKept : OpenResult
}
