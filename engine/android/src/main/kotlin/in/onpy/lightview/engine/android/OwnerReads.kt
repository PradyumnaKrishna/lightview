// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.content.Context
import android.webkit.MimeTypeMap
import `in`.onpy.lightview.engine.android.preview.MediaContentProvider
import `in`.onpy.lightview.engine.catalog.db.Asset_content
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.kept.db.KeptDatabase
import `in`.onpy.lightview.engine.preview.OpenedMaster
import `in`.onpy.lightview.engine.preview.PreviewFiles
import `in`.onpy.lightview.engine.preview.PreviewProcessor
import `in`.onpy.lightview.engine.source.MediaKind
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.work.nameOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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
    private val kept: KeptDatabase,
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
                val poster = kept.keptQueries.masterFor(content.content_key).executeAsOneOrNull()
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
            val stillBytes = content.motion_video_length?.let { content.size - it }
            when (val view = originals.view(originalFile(content), stillBytes)) {
                is ViewResult.Ready -> OriginalResult.Ready(view.file.path, view.size.first, view.size.second)
                is ViewResult.Unavailable -> OriginalResult.Unavailable(view.error)
                is ViewResult.Undecodable -> OriginalResult.Undecodable(view.reason)
            }
        }

    /** Saves the whole original of [assetId] to the phone's `Downloads/Light View`; a user read. */
    suspend fun saveOriginal(assetId: String): SaveResult = ownerRead { saveOriginalNow(assetId) }

    private suspend fun saveOriginalNow(assetId: String): SaveResult =
        withContext(Dispatchers.IO) {
            val content =
                database.previewQueries.contentOf(assetId).executeAsOneOrNull()
                    ?: return@withContext SaveResult.Failed("This file is no longer in the library")
            if (noMobileData()) {
                return@withContext SaveResult.Failed("Mobile data is set to download nothing; connect to Wi-Fi")
            }
            val name = nameOf(content.locator)
            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
            originals.save(originalFile(content), name, mime)
        }

    /**
     * The kept master of each photo in [assetIds], in order: its file's path, or null
     * for a photo with no master on the phone yet, a video, or an item gone from the
     * library. Reads nothing from the source, so sharing previews never downloads.
     */
    suspend fun keptPreviews(assetIds: List<String>): List<String?> =
        withContext(Dispatchers.IO) {
            assetIds.map { id ->
                database.previewQueries
                    .contentOf(id)
                    .executeAsOneOrNull()
                    ?.takeIf { MediaKind.fromDb(it.kind) == MediaKind.Image }
                    ?.let { files.master(it.content_key) }
                    ?.takeIf { it.isFile }
                    ?.path
            }
        }

    /**
     * The whole originals of [assetIds] as files under their own names, for the share
     * sheet; user reads, one result per item in order ([SaveResult.Saved] holds the
     * file's path).
     */
    suspend fun shareOriginals(assetIds: List<String>): List<SaveResult> =
        ownerRead {
            withContext(Dispatchers.IO) {
                if (noMobileData()) {
                    return@withContext assetIds.map {
                        SaveResult.Failed("Mobile data is set to download nothing; connect to Wi-Fi")
                    }
                }
                val contents = assetIds.map { database.previewQueries.contentOf(it).executeAsOneOrNull() }
                val found = contents.filterNotNull().map { originalFile(it) to nameOf(it.locator) }
                val shared = originals.share(found).iterator()
                contents.map {
                    if (it ==
                        null
                    ) {
                        SaveResult.Failed("This file is no longer in the library")
                    } else {
                        shared.next()
                    }
                }
            }
        }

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
            name = nameOf(content.locator),
            contentKey = content.content_key,
            locator = content.locator,
            source = source(content.source_id),
        )

    /** Mobile data is set to download nothing, and the phone is on it. */
    private fun noMobileData() = mobileData() == MobileData.Never && isMetered()

    private companion object {
        val OWNER_YIELD = Duration.ofMinutes(1).toMillis()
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
