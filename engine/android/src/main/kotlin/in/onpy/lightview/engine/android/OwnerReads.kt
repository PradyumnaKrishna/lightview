// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.content.Context
import android.webkit.MimeTypeMap
import `in`.onpy.lightview.engine.android.preview.MediaContentProvider
import `in`.onpy.lightview.engine.catalog.db.Asset_content
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.preview.OpenedMaster
import `in`.onpy.lightview.engine.preview.PreviewFiles
import `in`.onpy.lightview.engine.preview.PreviewProcessor
import `in`.onpy.lightview.engine.source.MediaKind
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.store.KeptStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.time.Duration

/**
 * The user's own reads: opening an item, viewing, saving and sharing originals, and the
 * previews already on the phone. They are counted in today's usage but never limited by
 * the budget, and the mobile-data rule "Never" applies to them as to background work.
 *
 * @param source a library folder's source for the user's reads, metered but unlimited.
 * @param mobileData the user's mobile-data setting now.
 * @param isMetered whether the phone is on a metered network now.
 */
class OwnerReads internal constructor(
    private val context: Context,
    private val database: CatalogDatabase,
    private val kept: KeptStore,
    private val files: PreviewFiles,
    private val previews: PreviewProcessor,
    private val originals: Originals,
    private val source: (sourceId: Long) -> MediaSource,
    private val mobileData: () -> MobileData,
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

    /**
     * Waits, at most a minute, while the user waits for a read of their own; background work calls it before
     * each file.
     */
    suspend fun awaitIdle() {
        withTimeoutOrNull(OWNER_YIELD) { waiting.first { it == 0 } }
    }

    /**
     * Opens an item in the viewer. A photo without a master is read now: a user read,
     * counted but never blocked by the budget, which keeps the master for next time.
     * Videos and motion clips stream through [MediaContentProvider] when played.
     */
    suspend fun open(assetId: String): OpenResult = ownerRead { openNow(assetId) }

    private suspend fun openNow(assetId: String): OpenResult =
        withContext(Dispatchers.IO) {
            val content =
                database.previewQueries.contentOf(assetId).executeAsOneOrNull()
                    ?: return@withContext OpenResult.Gone
            // "Never" on mobile data covers the user's own reads too: playing streams the
            // original, and a photo without a kept master would be downloaded now.
            val noMobileData = noMobileData()
            val video = MediaKind.fromDb(content.kind) == MediaKind.Video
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
            when (val master = previews.openMaster(assetId, source)) {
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

                OpenedMaster.Gone -> {
                    OpenResult.Gone
                }
            }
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
            if (noMobileData() &&
                !originals.hasView(content.content_key)
            ) {
                return@withContext OriginalResult.WaitingForWifi
            }
            when (val view = originals.view(originalFile(content))) {
                is ViewResult.Ready -> OriginalResult.Ready(view.file.path, view.size.first, view.size.second)
                is ViewResult.Unavailable -> OriginalResult.Unavailable(view.error)
                is ViewResult.Undecodable -> OriginalResult.Undecodable(view.reason)
            }
        }

    /** Saves the whole original of [assetId] to the phone's `Downloads/Light View`; a user read. */
    suspend fun saveOriginal(assetId: String): ItemExport = ownerRead { saveOriginalNow(assetId) }

    private suspend fun saveOriginalNow(assetId: String): ItemExport =
        withContext(Dispatchers.IO) {
            val content =
                when (val found = exportable(listOf(assetId)).single()) {
                    is Exportable.Found -> found.content
                    is Exportable.Refused -> return@withContext found.why
                }
            if (noMobileData()) return@withContext ItemExport.WaitingForWifi
            val name = content.name
            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
            originals.save(originalFile(content), name, mime)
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
                        .takeIf { MediaKind.fromDb(content.kind) == MediaKind.Image && it.isFile }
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

    /**
     * The whole originals of [assetIds] as files under their own names, for the share
     * sheet; user reads, one result per item in order. Cancelling stops the download
     * under way.
     */
    suspend fun shareOriginals(assetIds: List<String>): List<ItemExport> =
        ownerRead {
            withContext(Dispatchers.IO) {
                if (noMobileData()) return@withContext assetIds.map { ItemExport.WaitingForWifi }
                val items = exportable(assetIds)
                val found =
                    items.filterIsInstance<Exportable.Found>().map {
                        originalFile(
                            it.content,
                        ) to it.content.name
                    }
                val shared = originals.share(found).iterator()
                items.map {
                    when (it) {
                        is Exportable.Found -> shared.next()
                        is Exportable.Refused -> it.why
                    }
                }
            }
        }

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
                        ?.let { Exportable.Found(it) }
                        ?: Exportable.Refused(ItemExport.Gone)
                }
            }
        }
    }

    /** The user's hidden items among [assetIds]: never shared or saved (features 4.8). Call on IO. */
    private fun hiddenAmong(assetIds: List<String>): Set<String> =
        assetIds.chunked(CHUNK).flatMapTo(mutableSetOf()) { database.userMirrorQueries.hiddenAmong(it).executeAsList() }

    /** Empties the original cache, returning the bytes freed; viewing an original again downloads it again. */
    suspend fun clearOriginals(): Long =
        withContext(Dispatchers.IO) {
            val bytes = originals.cachedBytes()
            originals.clear()
            bytes
        }

    private fun originalFile(content: Asset_content) =
        OriginalFile(
            assetId = content.asset_id,
            name = content.name,
            contentKey = content.content_key,
            locator = content.locator,
            source = source(content.source_id),
            stillBytes = content.motion_video_length?.let { content.size - it },
        )

    /** Mobile data is set to download nothing, and the phone is on it. */
    private fun noMobileData() = mobileData() == MobileData.Never && isMetered()

    private companion object {
        val OWNER_YIELD = Duration.ofMinutes(1).toMillis()

        /** Stays well under SQLite's bound-parameter limit. */
        const val CHUNK = 500
    }
}

/** Outcome of [LightViewEngine.viewOriginal]. */
sealed interface OriginalResult {
    data class Ready(val path: String, val width: Int, val height: Int) : OriginalResult

    data class Unavailable(val error: SourceError) : OriginalResult

    data class Undecodable(val reason: String) : OriginalResult

    data object Gone : OriginalResult

    data object WaitingForWifi : OriginalResult
}

/** Outcome of [LightViewEngine.open]. */
sealed interface OpenResult {
    data class Photo(
        val masterPath: String,
        val width: Int,
        val height: Int,
        val motionClipUri: String?,
        val originalBytes: Long,
    ) : OpenResult

    data class Video(val uri: String, val posterPath: String?) : OpenResult

    data class Undecodable(val reason: String) : OpenResult

    data class Unavailable(val error: SourceError) : OpenResult

    data object Gone : OpenResult

    data object WaitingForWifi : OpenResult
}
