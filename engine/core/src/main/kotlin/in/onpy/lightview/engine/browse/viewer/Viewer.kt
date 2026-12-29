// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.browse.viewer

import `in`.onpy.lightview.engine.browse.BrowsePorts
import `in`.onpy.lightview.engine.browse.OriginalResult
import `in`.onpy.lightview.engine.browse.ViewResult
import `in`.onpy.lightview.engine.browse.timeline.FaceInItem
import `in`.onpy.lightview.engine.browse.timeline.PeopleFaces
import `in`.onpy.lightview.engine.browse.timeline.TimelineItem
import `in`.onpy.lightview.engine.browse.timeline.wallClock
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.data.kept.PreviewFiles
import `in`.onpy.lightview.engine.library.previews.Masters
import `in`.onpy.lightview.engine.library.previews.OpenedMaster
import `in`.onpy.lightview.engine.media.tags.UnreadableCause
import `in`.onpy.lightview.engine.source.MediaKind
import `in`.onpy.lightview.engine.source.PhoneSource
import `in`.onpy.lightview.engine.source.ReadPattern
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.SourceFile
import kotlinx.coroutines.withContext
import java.time.Instant
import kotlin.coroutines.CoroutineContext
import kotlin.math.roundToInt

/** What the viewer shows of an item. Every read here is the user's own: counted, never limited. */
class Viewer internal constructor(
    private val catalog: CatalogDatabase,
    private val files: PreviewFiles,
    private val masters: Masters,
    private val rules: OwnerReadRules,
    private val ports: BrowsePorts,
    private val faces: PeopleFaces,
    private val io: CoroutineContext,
) {
    /** Without [fetch] nothing is read, so background work doesn't wait for photos the viewer readies. */
    suspend fun open(assetId: String, fetch: Boolean = true): OpenResult =
        if (fetch) rules.gate.reading { openNow(assetId, fetch = true) } else openNow(assetId, fetch = false)

    suspend fun original(assetId: String): OriginalResult =
        rules.gate.reading {
            withContext(io) {
                val content =
                    catalog.previewQueries.contentOf(assetId).executeAsOneOrNull()
                        ?: return@withContext OriginalResult.Gone

                fun result(view: ViewResult) =
                    when (view) {
                        is ViewResult.Ready -> OriginalResult.Ready(view.file.path, view.size.first, view.size.second)
                        is ViewResult.Unavailable -> OriginalResult.Unavailable(view.error)
                        is ViewResult.Undecodable -> OriginalResult.Undecodable(view.reason)
                        is ViewResult.Failed -> OriginalResult.Failed(view.cause)
                    }
                val file = rules.fileOf(content)
                if (ports.originals.hasView(content.content_key)) {
                    return@withContext result(ports.originals.view(file))
                }
                if (rules.waitsForWifi()) return@withContext OriginalResult.WaitingForWifi
                ports.downloads.original(bytes = file.stillBytes ?: file.size) { tracker ->
                    result(ports.originals.view(file, tracker))
                } ?: OriginalResult.Stopped
            }
        }

    /** For the content provider's players: blocks on the catalog; the open reads through the metered source. */
    fun forPlayer(assetId: String): PlayableOriginal? =
        catalog.previewQueries.contentOf(assetId).executeAsOneOrNull()?.let { content ->
            PlayableOriginal(content.name, content.size, content.motion_video_length) {
                rules.source(content.source_id).open(content.locator, ReadPattern.Sequential)
            }
        }

    suspend fun details(assetId: String): ItemDetails? =
        withContext(io) {
            catalog.browseQueries.details(assetId).executeAsOneOrNull()?.let { row ->
                ItemDetails(
                    item =
                        TimelineItem(
                            id = row.id,
                            isVideo = row.kind == MediaKind.Video,
                            localDateTime = wallClock(row.local_date_time),
                            name = row.name,
                            durationMs = row.duration_ms,
                            width = row.width,
                            height = row.height,
                            orientation = row.orientation,
                            isMotionPhoto = row.motion_video_length != null,
                            isLivePhoto = row.live_video,
                            thumbnailPath = null,
                            isFavorite = row.favorite,
                            markable = row.fingerprint != null,
                            onPhone = row.source_id in catalog.librarySourceQueries.onPhone().executeAsList(),
                        ),
                    isArchived = row.archived,
                    isHidden = row.hidden,
                    city = row.city,
                    region = row.region,
                    country = row.country,
                    placeId = row.place_id,
                    sourceId = row.source_id,
                    folderPath = row.parent_path,
                    sizeBytes = row.size,
                    fileModifiedAt = Instant.ofEpochMilli(row.modified_at),
                    utcOffsetMinutes = row.utc_offset_minutes,
                    dateSource = row.date_source,
                    make = row.make,
                    model = row.model,
                    lens = row.lens,
                    iso = row.iso,
                    fNumber = row.f_number,
                    exposureTime = row.exposure_time,
                    focalLength = row.focal_length,
                    latitude = row.latitude,
                    longitude = row.longitude,
                    rating = row.rating,
                    description = row.description,
                    burstId = row.burst_id,
                    mimeType = row.mime_type,
                    unreadable = row.error?.let(UnreadableCause::of),
                )
            }
        }

    /** Null while People is off; a hidden person's faces are left out. */
    suspend fun faces(itemId: String): List<FaceInItem>? = faces.shownIn(itemId)

    private suspend fun openNow(assetId: String, fetch: Boolean): OpenResult =
        withContext(io) {
            val content =
                catalog.previewQueries.contentOf(assetId).executeAsOneOrNull()
                    ?: return@withContext openFromTrash(assetId)
            if (rules.onPhone(content.source_id)) {
                return@withContext openOnPhone(content.locator, content.kind) {
                    motionClip(assetId, content.motion_video_length)
                }
            }
            val video = content.kind == MediaKind.Video
            if (video && !plays(assetId)) return@withContext OpenResult.TooLarge
            if (!fetch && !video && !files.master(content.content_key).isFile) return@withContext OpenResult.NotKept
            // On a metered network without originals on mobile data, a video would stream its original and a photo
            // without a kept master would download it.
            val noMobileData = rules.waitsForWifi()
            if (noMobileData && (video || !files.master(content.content_key).isFile)) {
                return@withContext OpenResult.WaitingForWifi
            }
            if (video) {
                val poster = files.master(content.content_key)
                val kept = poster.isFile && masters.keptMaster(content.content_key) !is OpenedMaster.Undecodable
                return@withContext OpenResult.Video(ports.players.assetLink(assetId), poster.path.takeIf { kept })
            }
            val master =
                if (fetch) {
                    masters.openMaster(content, rules.source(content.source_id))
                } else {
                    masters.keptMaster(content.content_key) ?: return@withContext OpenResult.NotKept
                }
            when (master) {
                is OpenedMaster.Ready -> {
                    OpenResult.Photo(
                        masterPath = master.file.path,
                        width = master.width,
                        height = master.height,
                        motionClipUri = if (noMobileData) null else motionClip(assetId, content.motion_video_length),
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

    /** To the catalog a photo in Android's trash is missing, but its file is on the phone until Android deletes it. */
    private fun openFromTrash(assetId: String): OpenResult =
        catalog.sourceObjectQueries
            .phoneFilesOf(listOf(assetId))
            .executeAsOneOrNull()
            ?.let { openOnPhone(it.locator, it.kind) { null } }
            ?: OpenResult.Gone

    /** Nothing is fetched or kept: Android's own file is shown, decoded no larger than [PHONE_VIEW_SIDE]. */
    private fun openOnPhone(locator: String, kind: MediaKind, motionClip: () -> String?): OpenResult {
        val id = PhoneSource.idOf(locator)
        val shown =
            try {
                ports.display.shown(id)
            } catch (_: SourceException) {
                return OpenResult.NoPhoneAccess
            } ?: return OpenResult.Gone
        if (kind == MediaKind.Video) {
            return if (ports.players.plays(shown.width, shown.height)) {
                OpenResult.Video(ports.display.link(id), posterPath = null)
            } else {
                OpenResult.TooLarge
            }
        }
        val scale = PHONE_VIEW_SIDE.toDouble() / maxOf(shown.width, shown.height, PHONE_VIEW_SIDE)
        return OpenResult.Photo(
            masterPath = shown.path,
            width = (shown.width * scale).roundToInt(),
            height = (shown.height * scale).roundToInt(),
            motionClipUri = motionClip(),
            originalBytes = 0,
        )
    }

    private fun plays(assetId: String): Boolean {
        val row = catalog.browseQueries.details(assetId).executeAsOneOrNull() ?: return true
        return ports.players.plays(row.width?.toInt() ?: 0, row.height?.toInt() ?: 0)
    }

    private fun motionClip(assetId: String, motionVideoLength: Long?): String? =
        if (motionVideoLength != null) {
            ports.players.motionLink(assetId)
        } else {
            catalog.assetMetadataQueries
                .liveVideoFor(assetId)
                .executeAsOneOrNull()
                ?.let(ports.players::assetLink)
        }

    private companion object {
        /** A phone's original can be 50 MP; at this long side five fit the viewer's image cache. */
        const val PHONE_VIEW_SIDE = 3072
    }
}

/** An original a player streams: [open] reads it through the metered source. */
class PlayableOriginal(val name: String, val size: Long, val motionVideoLength: Long?, val open: () -> SourceFile)

sealed interface OpenResult {
    /** [masterPath] is null for a photo in Android's trash, which `PhoneItems.trashedPhoto` reads. */
    data class Photo(
        val masterPath: String?,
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

data class ItemDetails(
    val item: TimelineItem,
    val sourceId: Long,
    val folderPath: String,
    val sizeBytes: Long,
    val fileModifiedAt: Instant,
    val utcOffsetMinutes: Long?,
    /** Which rule set the date, e.g. `SubSecDateTimeOriginal`; `FileModified` when no date was found. */
    val dateSource: String?,
    val make: String?,
    val model: String?,
    val lens: String?,
    val iso: Long?,
    val fNumber: Double?,
    val exposureTime: String?,
    val focalLength: Double?,
    val latitude: Double?,
    val longitude: Double?,
    val rating: Long?,
    val description: String?,
    val burstId: String?,
    val mimeType: String?,
    /** The reader's own reason is technical, so it is shown only among problem files. */
    val unreadable: UnreadableCause?,
    val isArchived: Boolean,
    val isHidden: Boolean,
    val city: String?,
    val region: String?,
    val country: String?,
    /** The catalog place it is named after, as a search names it. */
    val placeId: String?,
) {
    val camera: String? get() = listOfNotNull(make, model).joinToString(" ").trim().ifEmpty { null }

    val dateFromFile: Boolean get() = dateSource == "FileModified"
}
