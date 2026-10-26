// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview

import `in`.onpy.lightview.engine.android.EngineStatus
import `in`.onpy.lightview.engine.android.FolderEntry
import `in`.onpy.lightview.engine.android.FolderStatus
import `in`.onpy.lightview.engine.android.ItemDetails
import `in`.onpy.lightview.engine.android.MonthBucket
import `in`.onpy.lightview.engine.android.ScanSummary
import `in`.onpy.lightview.engine.android.TimelineItem
import `in`.onpy.lightview.engine.scan.ScanStatus
import java.time.ZoneOffset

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
    )

private fun FolderStatus.toMessage() =
    FolderMessage(
        id = id,
        displayName = displayName,
        presentFiles = presentFiles,
        missingFiles = missingFiles,
        pendingMetadata = pendingMetadata,
        unreadableFiles = unreadableFiles,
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
    )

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
    )

private fun ScanStatus.toMessage() =
    when (this) {
        ScanStatus.Running -> ScanState.RUNNING
        ScanStatus.Complete -> ScanState.COMPLETE
        ScanStatus.Incomplete -> ScanState.INCOMPLETE
        ScanStatus.Failed -> ScanState.FAILED
        ScanStatus.Interrupted -> ScanState.INTERRUPTED
    }
