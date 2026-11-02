// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview

import `in`.onpy.lightview.engine.android.AddFolderResult
import `in`.onpy.lightview.engine.android.AlbumChange
import `in`.onpy.lightview.engine.android.AlbumItemsChange
import `in`.onpy.lightview.engine.android.AlbumSummary
import `in`.onpy.lightview.engine.android.BackupProgress
import `in`.onpy.lightview.engine.android.BackupResult
import `in`.onpy.lightview.engine.android.CreateAlbumResult
import `in`.onpy.lightview.engine.android.DayBucket
import `in`.onpy.lightview.engine.android.EngineStatus
import `in`.onpy.lightview.engine.android.ExportResult
import `in`.onpy.lightview.engine.android.FolderEntry
import `in`.onpy.lightview.engine.android.FolderStatus
import `in`.onpy.lightview.engine.android.HealthCheck
import `in`.onpy.lightview.engine.android.ImportResult
import `in`.onpy.lightview.engine.android.ItemDetails
import `in`.onpy.lightview.engine.android.ItemsChange
import `in`.onpy.lightview.engine.android.MobileData
import `in`.onpy.lightview.engine.android.OpenResult
import `in`.onpy.lightview.engine.android.OriginalResult
import `in`.onpy.lightview.engine.android.PlaceCount
import `in`.onpy.lightview.engine.android.PlaceFilter
import `in`.onpy.lightview.engine.android.PreviewEstimate
import `in`.onpy.lightview.engine.android.PreviewScope
import `in`.onpy.lightview.engine.android.Problem
import `in`.onpy.lightview.engine.android.RcloneImportResult
import `in`.onpy.lightview.engine.android.RestoreFile
import `in`.onpy.lightview.engine.android.SaveResult
import `in`.onpy.lightview.engine.android.ScanSummary
import `in`.onpy.lightview.engine.android.SearchQuery
import `in`.onpy.lightview.engine.android.StageResult
import `in`.onpy.lightview.engine.android.TimelineItem
import `in`.onpy.lightview.engine.android.UnlistedFolder
import `in`.onpy.lightview.engine.backup.BackupManifest
import `in`.onpy.lightview.engine.catalog.db.Run_log
import `in`.onpy.lightview.engine.scan.ScanStatus
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.user.Mark
import `in`.onpy.lightview.engine.work.Activity
import `in`.onpy.lightview.engine.work.WorkAttempts
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeParseException
import `in`.onpy.lightview.engine.android.HealthKind as EngineHealthKind
import `in`.onpy.lightview.engine.android.MediaType as EngineMediaType
import `in`.onpy.lightview.engine.android.ProblemCause as EngineProblemCause
import `in`.onpy.lightview.engine.android.ProblemKind as EngineProblemKind

// Engine types → Pigeon messages. Instants travel as epoch milliseconds; wall-clock
// capture times as epoch milliseconds read as UTC.

internal fun EngineStatus.toMessage() =
    StatusMessage(
        folders = folders.map { it.toMessage() },
        indexing = indexing,
        nextDailyRunAtMillis = nextDailyRunAt?.toEpochMilli(),
        dailyBudgetBytes = settings.dailyBudgetBytes,
        mobileData =
            when (settings.mobileData) {
                MobileData.Never -> MobileDataChoice.NEVER
                MobileData.OpenedOnly -> MobileDataChoice.OPENED_ONLY
                MobileData.Everything -> MobileDataChoice.EVERYTHING
            },
        previewScope = settings.previewScope.toMessage(),
        pausedUntilMillis = settings.pausedUntil?.toEpochMilli(),
        workInForeground = settings.workInForeground,
        groupByDate = settings.groupByDate,
        timelineColumns = settings.timelineColumns?.toLong(),
        originalCacheBytes = settings.originalCacheBytes,
        downloadedTodayBytes = downloadedTodayBytes,
        mastersWhileChargingOnly = settings.mastersWhileChargingOnly,
        downloadsPaused = settings.downloadsPaused,
        downloadingPreviews = downloadingPreviews,
        keptMasterBytes = keptMasterBytes,
        appLock = settings.appLock,
        choicesGeneration = choicesGeneration,
        problemFiles = problemFiles,
        unlistedFolders = unlistedFolders,
        storagePaused = storagePaused,
    )

internal fun OriginalResult.toMessage() =
    when (this) {
        is OriginalResult.Ready -> OriginalMessage(OriginalOutcome.READY, path, width.toLong(), height.toLong(), null)
        is OriginalResult.Unavailable -> OriginalMessage(OriginalOutcome.UNAVAILABLE, null, null, null, error.name)
        is OriginalResult.Undecodable -> OriginalMessage(OriginalOutcome.UNDECODABLE, null, null, null, reason)
        OriginalResult.Gone -> OriginalMessage(OriginalOutcome.GONE, null, null, null, null)
        OriginalResult.WaitingForWifi -> OriginalMessage(OriginalOutcome.WAITING_FOR_WIFI, null, null, null, null)
    }

internal fun SaveResult.toMessage() =
    when (this) {
        is SaveResult.Saved -> SaveMessage(SaveOutcome.SAVED, where, null)
        is SaveResult.Unavailable -> SaveMessage(SaveOutcome.UNAVAILABLE, null, error.name)
        is SaveResult.Failed -> SaveMessage(SaveOutcome.FAILED, null, reason)
    }

internal fun HealthCheck.toMessage(ignored: Boolean) =
    HealthCheckMessage(kind = kind.toMessage(), ok = ok, detail = detail, ignored = ignored)

internal fun EngineHealthKind.toMessage() =
    when (this) {
        EngineHealthKind.Listing -> HealthKind.LISTING
        EngineHealthKind.Details -> HealthKind.DETAILS
        EngineHealthKind.LastRun -> HealthKind.LAST_RUN
        EngineHealthKind.BatteryExempt -> HealthKind.BATTERY_EXEMPT
        EngineHealthKind.StandbyBucket -> HealthKind.STANDBY_BUCKET
        EngineHealthKind.PowerSave -> HealthKind.POWER_SAVE
        EngineHealthKind.BackgroundRestricted -> HealthKind.BACKGROUND_RESTRICTED
        EngineHealthKind.SamsungSleeping -> HealthKind.SAMSUNG_SLEEPING
        EngineHealthKind.Storage -> HealthKind.STORAGE
        EngineHealthKind.DriveClient -> HealthKind.DRIVE_CLIENT
    }

internal fun HealthKind.toEngine() = EngineHealthKind.entries.first { it.toMessage() == this }

internal fun Run_log.toMessage() =
    RunMessage(
        work = work,
        trigger = trigger,
        startedAtMillis = started_at,
        finishedAtMillis = finished_at,
        outcome = outcome,
        detail = detail,
        standbyBucket = standby_bucket,
        batteryExempt = battery_exempt?.let { it != 0L },
        charging = charging?.let { it != 0L },
        foreground = foreground?.let { it != 0L },
    )

internal fun PreviewScope.toMessage() =
    when (this) {
        PreviewScope.All -> PreviewScopeChoice.ALL
        PreviewScope.LastYear -> PreviewScopeChoice.LAST_YEAR
        PreviewScope.Opened -> PreviewScopeChoice.OPENED
    }

internal fun PreviewScopeChoice.toEngine() =
    when (this) {
        PreviewScopeChoice.ALL -> PreviewScope.All
        PreviewScopeChoice.LAST_YEAR -> PreviewScope.LastYear
        PreviewScopeChoice.OPENED -> PreviewScope.Opened
    }

internal fun MobileDataChoice.toEngine() =
    when (this) {
        MobileDataChoice.NEVER -> MobileData.Never
        MobileDataChoice.OPENED_ONLY -> MobileData.OpenedOnly
        MobileDataChoice.EVERYTHING -> MobileData.Everything
    }

internal fun PreviewEstimate.toMessage() =
    PreviewEstimateMessage(
        scope = scope.toMessage(),
        items = items,
        downloadBytes = downloadBytes,
        storageBytes = storageBytes,
    )

internal fun Activity.Snapshot.toMessage() =
    ActivityMessage(
        inFlight = inFlight.map { it.toMessage(finished = null) },
        recent = recent.map { it.work.toMessage(it) },
    )

private fun Activity.Work.toMessage(finished: Activity.Finished?) =
    WorkItemMessage(
        stage =
            when (stage) {
                Activity.Stage.Listing -> WorkStage.LISTING
                Activity.Stage.Details -> WorkStage.DETAILS
                Activity.Stage.Preview -> WorkStage.PREVIEW
                Activity.Stage.Opening -> WorkStage.OPENING
            },
        id = assetId,
        name = name,
        bytesRead = bytesRead,
        totalBytes = totalBytes,
        startedAtMillis = startedAt.toEpochMilli(),
        finishedAtMillis = finished?.finishedAt?.toEpochMilli(),
        outcome =
            when (finished?.outcome) {
                null -> null
                Activity.Outcome.Done -> WorkOutcome.DONE
                Activity.Outcome.Failed -> WorkOutcome.FAILED
                Activity.Outcome.Stopped -> WorkOutcome.STOPPED
            },
        detail = finished?.detail,
    )

internal fun Problem.toMessage() =
    ProblemMessage(
        id = assetId,
        kind =
            when (kind) {
                EngineProblemKind.Waiting -> ProblemKind.WAITING
                EngineProblemKind.SetAside -> ProblemKind.SET_ASIDE
                EngineProblemKind.Unreadable -> ProblemKind.UNREADABLE
                EngineProblemKind.Undecodable -> ProblemKind.UNDECODABLE
            },
        stage =
            when (stage) {
                WorkAttempts.Stage.Metadata -> ProblemStage.DETAILS
                WorkAttempts.Stage.Master -> ProblemStage.PREVIEW
            },
        name = name,
        folder = folder,
        size = size,
        isVideo = isVideo,
        thumbnailPath = thumbnailPath,
        thumbHash = thumbHash,
        attempts = attempts,
        maxAttempts = maxAttempts.toLong(),
        cause =
            when (cause) {
                null -> null
                EngineProblemCause.NotFound -> ProblemCause.NOT_FOUND
                EngineProblemCause.Changed -> ProblemCause.CHANGED
                EngineProblemCause.ReadFailed -> ProblemCause.READ_FAILED
                EngineProblemCause.Interrupted -> ProblemCause.INTERRUPTED
                EngineProblemCause.Other -> ProblemCause.OTHER
            },
        detail = detail,
        lastAttemptAtMillis = lastAttemptAt?.toEpochMilli(),
        nextAttemptAtMillis = nextAttemptAt?.toEpochMilli(),
        ignored = ignored,
        hidden = hidden,
    )

internal fun UnlistedFolder.toMessage() =
    UnlistedFolderMessage(
        folderId = folderId,
        folderName = folderName,
        path = path,
        cause =
            when (error) {
                SourceError.NotFound -> ListingCause.NOT_FOUND
                SourceError.PermissionRevoked, SourceError.AuthExpired -> ListingCause.NO_ACCESS
                SourceError.Offline, SourceError.RateLimited -> ListingCause.UNREACHABLE
                SourceError.Unknown, SourceError.Changed, SourceError.ReadFailed -> ListingCause.OTHER
            },
        atMillis = at?.toEpochMilli(),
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
        tilesWaitingForPreview = tilesWaitingForMaster,
        needsRepick = needsRepick,
        heldMissing = heldMissing,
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
        waitingForSource = status == ScanStatus.Running && cause != null,
    )

internal fun DayBucket.toMessage() = DayMessage(epochDay = day.toEpochDay(), count = count)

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
                originalBytes = originalBytes,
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

        OpenResult.WaitingForWifi -> {
            OpenItemMessage(outcome = OpenOutcome.WAITING_FOR_WIFI)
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

private fun importFailure(outcome: ImportOutcome, reason: String?) =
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

internal fun BackupResult.toMessage() =
    when (this) {
        is BackupResult.Saved -> BackupMessage(ExportOutcome.SAVED, path, null)
        is BackupResult.Failed -> BackupMessage(ExportOutcome.FAILED, null, reason)
    }

internal fun BackupProgress.toMessage() = BackupProgressMessage(written = written, total = total)

internal fun RestoreFile.toMessage() =
    when (this) {
        is RestoreFile.Choices -> RestoreMessage(RestoreOutcome.CHOICES, result.toMessage(), null, null)
        is RestoreFile.Backup -> RestoreMessage(RestoreOutcome.FULL_BACKUP, null, manifest.toSummary(), null)
        is RestoreFile.Invalid -> RestoreMessage(RestoreOutcome.INVALID, null, null, reason)
        is RestoreFile.Unreadable -> RestoreMessage(RestoreOutcome.UNREADABLE, null, null, reason)
    }

private fun BackupManifest.toSummary() =
    BackupSummaryMessage(
        createdAtMillis = createdAt.toEpochMilli(),
        includesPreviews = includesPreviews,
        thumbnails = thumbnails.toLong(),
        previews = previews.toLong(),
        bytes = databaseBytes + thumbnailBytes + previewBytes,
    )

internal fun StageResult.toMessage() =
    when (this) {
        StageResult.Staged -> RestoreStageMessage(RestoreStageOutcome.STAGED, null)
        is StageResult.Invalid -> RestoreStageMessage(RestoreStageOutcome.INVALID, reason)
        is StageResult.Failed -> RestoreStageMessage(RestoreStageOutcome.FAILED, reason)
    }

/**
 * The engine's query for a search from the app. Dates that do not parse are dropped
 * rather than failing the search: the app sends only dates it formatted itself.
 */
internal fun SearchMessage.toQuery() =
    SearchQuery(
        text = text,
        from = fromDate?.let(::parseDate),
        to = toDate?.let(::parseDate),
        types =
            mediaTypes.mapTo(mutableSetOf()) {
                when (it) {
                    MediaType.PHOTO -> EngineMediaType.Photo
                    MediaType.VIDEO -> EngineMediaType.Video
                    MediaType.MOTION_PHOTO -> EngineMediaType.MotionPhoto
                    MediaType.LIVE_PHOTO -> EngineMediaType.LivePhoto
                    MediaType.RAW -> EngineMediaType.Raw
                    MediaType.SCREENSHOT -> EngineMediaType.Screenshot
                    MediaType.PANORAMA -> EngineMediaType.Panorama
                }
            },
        camera = camera,
        place = place?.let { PlaceFilter(it.city, it.region, it.country) },
    )

internal fun RcloneImportResult.toMessage() =
    when (this) {
        is RcloneImportResult.Imported -> {
            RcloneImportMessage(RcloneImportOutcome.IMPORTED, remotes, clients, null)
        }

        is RcloneImportResult.Invalid -> {
            RcloneImportMessage(RcloneImportOutcome.INVALID, emptyList(), emptyList(), reason)
        }

        is RcloneImportResult.Unreadable -> {
            RcloneImportMessage(RcloneImportOutcome.UNREADABLE, emptyList(), emptyList(), reason)
        }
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
