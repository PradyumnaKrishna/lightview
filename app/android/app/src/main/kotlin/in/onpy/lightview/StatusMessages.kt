// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview

import `in`.onpy.lightview.engine.android.AddFolderResult
import `in`.onpy.lightview.engine.android.AlbumChange
import `in`.onpy.lightview.engine.android.AlbumItemsChange
import `in`.onpy.lightview.engine.android.AlbumSummary
import `in`.onpy.lightview.engine.android.CreateAlbumResult
import `in`.onpy.lightview.engine.android.EngineStatus
import `in`.onpy.lightview.engine.android.ExportResult
import `in`.onpy.lightview.engine.android.FolderEntry
import `in`.onpy.lightview.engine.android.FolderStatus
import `in`.onpy.lightview.engine.android.ImportResult
import `in`.onpy.lightview.engine.android.ItemDetails
import `in`.onpy.lightview.engine.android.ItemsChange
import `in`.onpy.lightview.engine.android.MonthBucket
import `in`.onpy.lightview.engine.android.OpenResult
import `in`.onpy.lightview.engine.android.PlaceCount
import `in`.onpy.lightview.engine.android.PlaceFilter
import `in`.onpy.lightview.engine.android.RcloneImportResult
import `in`.onpy.lightview.engine.android.ScanSummary
import `in`.onpy.lightview.engine.android.SearchQuery
import `in`.onpy.lightview.engine.android.TimelineItem
import `in`.onpy.lightview.engine.scan.ScanStatus
import `in`.onpy.lightview.engine.source.MediaKind
import `in`.onpy.lightview.engine.user.Mark
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeParseException

// Engine types → Pigeon messages. Instants travel as epoch milliseconds; wall-clock
// capture times as epoch milliseconds read as UTC.

internal fun EngineStatus.toMessage() =
    StatusMessage(
        folders = folders.map { it.toMessage() },
        indexing = indexing,
        nextDailyRunAtMillis = nextDailyRunAt?.toEpochMilli(),
        dailyBudgetBytes = settings.dailyBudgetBytes,
        wifiOnly = settings.wifiOnly,
        downloadedTodayBytes = downloadedTodayBytes,
        mastersWhileChargingOnly = settings.mastersWhileChargingOnly,
        downloadsPaused = settings.downloadsPaused,
        downloadingPreviews = downloadingPreviews,
        keptMasterBytes = keptMasterBytes,
        appLock = settings.appLock,
        choicesGeneration = choicesGeneration,
    )

private fun FolderStatus.toMessage() =
    FolderMessage(
        id = id,
        displayName = displayName,
        presentFiles = presentFiles,
        missingFiles = missingFiles,
        pendingMetadata = pendingMetadata,
        unreadableFiles = unreadableFiles,
        pendingThumbnails = pendingThumbnails,
        pendingMasters = pendingMasters,
        needsRepick = needsRepick,
        lastScan = lastScan?.toMessage(),
    )

private fun ScanSummary.toMessage() =
    ScanMessage(
        status = status.toMessage(),
        startedAtMillis = startedAt.toEpochMilli(),
        finishedAtMillis = finishedAt?.toEpochMilli(),
        seen = seen,
        added = added,
        changed = changed,
        moved = moved,
        missing = missing,
        reappeared = reappeared,
        ignored = ignored,
        error = error,
    )

internal fun MonthBucket.toMessage() =
    MonthMessage(year = month.year.toLong(), month = month.monthValue.toLong(), count = count)

internal fun FolderEntry.toMessage() = FolderEntryMessage(folderId = sourceId, path = path, count = count)

internal fun TimelineItem.toMessage() =
    ItemMessage(
        id = id,
        isVideo = isVideo,
        localDateTimeMillis = localDateTime.toInstant(ZoneOffset.UTC).toEpochMilli(),
        name = name,
        durationMs = durationMs,
        width = width,
        height = height,
        orientation = orientation,
        isMotionPhoto = isMotionPhoto,
        isLivePhoto = isLivePhoto,
        thumbnailPath = thumbnailPath,
        thumbHash = thumbHash,
        isFavorite = isFavorite,
        markable = markable,
    )

internal fun OpenResult.toMessage(): OpenItemMessage =
    when (this) {
        is OpenResult.Photo -> {
            OpenItemMessage(
                outcome = OpenOutcome.PHOTO,
                masterPath = masterPath,
                width = width.toLong(),
                height = height.toLong(),
                motionClipUri = motionClipUri,
            )
        }

        is OpenResult.Video -> {
            OpenItemMessage(outcome = OpenOutcome.VIDEO, videoUri = uri, posterPath = posterPath)
        }

        is OpenResult.Undecodable -> {
            OpenItemMessage(outcome = OpenOutcome.UNDECODABLE, reason = reason)
        }

        is OpenResult.Unavailable -> {
            OpenItemMessage(outcome = OpenOutcome.UNAVAILABLE, reason = error.name)
        }

        OpenResult.Gone -> {
            OpenItemMessage(outcome = OpenOutcome.GONE)
        }
    }

internal fun ItemDetails.toMessage() =
    ItemDetailsMessage(
        item = item.toMessage(),
        folderPath = folderPath,
        sizeBytes = sizeBytes,
        fileModifiedAtMillis = fileModifiedAt.toEpochMilli(),
        capturedAtMillis = capturedAt?.toEpochMilli(),
        utcOffsetMinutes = utcOffsetMinutes,
        dateSource = dateSource,
        make = make,
        model = model,
        lens = lens,
        iso = iso,
        fNumber = fNumber,
        exposureTime = exposureTime,
        focalLength = focalLength,
        latitude = latitude,
        longitude = longitude,
        rating = rating,
        description = description,
        burstId = burstId,
        mimeType = mimeType,
        unreadableReason = unreadableReason,
        isArchived = isArchived,
        isHidden = isHidden,
        place = place,
    )

internal fun MarkKind.toMark() =
    when (this) {
        MarkKind.FAVORITE -> Mark.Favorite
        MarkKind.ARCHIVED -> Mark.Archived
        MarkKind.HIDDEN -> Mark.Hidden
    }

internal fun ItemsChange.toMessage() = ItemsChangeMessage(changed = changed.toLong(), notReady = notReady)

internal fun AlbumSummary.toMessage() = AlbumMessage(id = id, name = name, count = count, cover = cover?.toMessage())

internal fun AlbumChange.toMessage() =
    when (this) {
        AlbumChange.Done -> AlbumOutcome.DONE
        AlbumChange.NotFound -> AlbumOutcome.NOT_FOUND
        AlbumChange.InvalidName -> AlbumOutcome.INVALID_NAME
        AlbumChange.NotReady -> AlbumOutcome.NOT_READY
    }

internal fun CreateAlbumResult.toMessage() =
    when (this) {
        is CreateAlbumResult.Created -> CreateAlbumMessage(outcome = AlbumOutcome.DONE, albumId = albumId)
        CreateAlbumResult.InvalidName -> CreateAlbumMessage(outcome = AlbumOutcome.INVALID_NAME, albumId = null)
    }

internal fun AlbumItemsChange.toMessage() = AlbumItemsMessage(outcome = result.toMessage(), notReady = notReady)

internal fun ExportResult.toMessage() =
    when (this) {
        is ExportResult.Saved -> {
            ExportMessage(
                outcome = ExportOutcome.SAVED,
                path = path,
                marks = marks.toLong(),
                albums = albums.toLong(),
                reason = null,
            )
        }

        is ExportResult.Failed -> {
            ExportMessage(outcome = ExportOutcome.FAILED, path = null, marks = 0, albums = 0, reason = reason)
        }
    }

internal fun ImportResult.toMessage() =
    when (this) {
        is ImportResult.Imported -> {
            ImportMessage(
                outcome = ImportOutcome.IMPORTED,
                marksAdded = report.marksAdded.toLong(),
                albumsAdded = report.albumsAdded.toLong(),
                albumItemsAdded = report.albumItemsAdded.toLong(),
                matched = report.matched.toLong(),
                waiting = report.waiting.toLong(),
                skipped = skipped.toLong(),
                reason = null,
            )
        }

        is ImportResult.Invalid -> {
            importFailure(ImportOutcome.INVALID, reason)
        }

        is ImportResult.Unreadable -> {
            importFailure(ImportOutcome.UNREADABLE, reason)
        }
    }

internal fun importFailure(outcome: ImportOutcome, reason: String?) =
    ImportMessage(
        outcome = outcome,
        marksAdded = 0,
        albumsAdded = 0,
        albumItemsAdded = 0,
        matched = 0,
        waiting = 0,
        skipped = 0,
        reason = reason,
    )

/**
 * The engine's query for a search from the app. Dates that do not parse are dropped
 * rather than failing the search: the app sends only dates it formatted itself.
 */
internal fun SearchMessage.toQuery() =
    SearchQuery(
        text = text,
        from = fromDate?.let(::parseDate),
        to = toDate?.let(::parseDate),
        kind =
            when (media) {
                MediaFilter.PHOTOS -> MediaKind.Image
                MediaFilter.VIDEOS -> MediaKind.Video
                MediaFilter.ANY -> null
            },
        camera = camera,
        place = place?.let { PlaceFilter(it.city, it.region, it.country) },
    )

internal fun RcloneImportResult.toMessage() =
    when (this) {
        is RcloneImportResult.Imported -> RcloneImportMessage(RcloneImportOutcome.IMPORTED, remotes, null)
        is RcloneImportResult.Invalid -> RcloneImportMessage(RcloneImportOutcome.INVALID, emptyList(), reason)
        is RcloneImportResult.Unreadable -> RcloneImportMessage(RcloneImportOutcome.UNREADABLE, emptyList(), reason)
    }

internal fun AddFolderResult.toOutcome() =
    when (this) {
        is AddFolderResult.Added -> AddFolderOutcome.ADDED
        is AddFolderResult.AlreadyAdded -> AddFolderOutcome.ALREADY_ADDED
        AddFolderResult.GrantRejected -> AddFolderOutcome.PERMISSION_REJECTED
        AddFolderResult.RemoteUnusable -> AddFolderOutcome.REMOTE_UNUSABLE
        is AddFolderResult.FolderUnreadable -> AddFolderOutcome.FOLDER_UNREADABLE
    }

internal fun PlaceCount.toMessage() = PlaceMessage(city = city, region = region, country = country, count = count)

private fun parseDate(text: String) =
    try {
        LocalDate.parse(text)
    } catch (e: DateTimeParseException) {
        null
    }

private fun ScanStatus.toMessage() =
    when (this) {
        ScanStatus.Running -> ScanState.RUNNING
        ScanStatus.Complete -> ScanState.COMPLETE
        ScanStatus.Incomplete -> ScanState.INCOMPLETE
        ScanStatus.Failed -> ScanState.FAILED
        ScanStatus.Interrupted -> ScanState.INTERRUPTED
    }
