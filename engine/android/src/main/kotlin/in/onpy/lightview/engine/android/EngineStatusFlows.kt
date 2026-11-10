// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.ApplicationInfo
import android.net.ConnectivityManager
import android.os.StatFs
import android.os.storage.StorageManager
import android.util.Log
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkManager
import `in`.onpy.lightview.engine.android.preview.AndroidPreviewCodec
import `in`.onpy.lightview.engine.android.preview.PlayableOriginal
import `in`.onpy.lightview.engine.android.preview.Playback
import `in`.onpy.lightview.engine.android.preview.SourceDescriptors
import `in`.onpy.lightview.engine.android.preview.VideoFrames
import `in`.onpy.lightview.engine.android.work.IndexWork
import `in`.onpy.lightview.engine.android.work.PreviewWork
import `in`.onpy.lightview.engine.android.work.ResumeWork
import `in`.onpy.lightview.engine.android.work.SyncWork
import `in`.onpy.lightview.engine.android.work.TRANSFER_JOB_PASS
import `in`.onpy.lightview.engine.android.work.TransferJobs
import `in`.onpy.lightview.engine.android.work.UserJobs
import `in`.onpy.lightview.engine.android.work.WorkNotification
import `in`.onpy.lightview.engine.android.work.indexProgress
import `in`.onpy.lightview.engine.android.work.previewProgress
import `in`.onpy.lightview.engine.backup.LibraryBackup
import `in`.onpy.lightview.engine.budget.DownloadBudget
import `in`.onpy.lightview.engine.budget.MeteredMediaSource
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.diagnostics.DiagnosticsReport
import `in`.onpy.lightview.engine.io.LocalFiles
import `in`.onpy.lightview.engine.io.LocalStorage
import `in`.onpy.lightview.engine.io.StorageFull
import `in`.onpy.lightview.engine.library.CheckKind
import `in`.onpy.lightview.engine.library.Health
import `in`.onpy.lightview.engine.library.Issues
import `in`.onpy.lightview.engine.library.Library
import `in`.onpy.lightview.engine.library.LibraryStatus
import `in`.onpy.lightview.engine.library.Severity
import `in`.onpy.lightview.engine.library.StatusFacts
import `in`.onpy.lightview.engine.metadata.GeoPoint
import `in`.onpy.lightview.engine.metadata.MetadataProcessor
import `in`.onpy.lightview.engine.metadata.ProcessReport
import `in`.onpy.lightview.engine.metadata.StopReason
import `in`.onpy.lightview.engine.pipeline.Maintenance
import `in`.onpy.lightview.engine.pipeline.RepairKind
import `in`.onpy.lightview.engine.pipeline.RepairTarget
import `in`.onpy.lightview.engine.places.PlaceProcessor
import `in`.onpy.lightview.engine.preview.MasterReport
import `in`.onpy.lightview.engine.preview.PreviewFiles
import `in`.onpy.lightview.engine.preview.PreviewProcessor
import `in`.onpy.lightview.engine.preview.Previews
import `in`.onpy.lightview.engine.preview.ThumbnailReport
import `in`.onpy.lightview.engine.scan.ScanReport
import `in`.onpy.lightview.engine.scan.ScanStatus
import `in`.onpy.lightview.engine.scan.Scanner
import `in`.onpy.lightview.engine.source.DRIVE_API
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.ReadPattern
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.check
import `in`.onpy.lightview.engine.store.KeptStore
import `in`.onpy.lightview.engine.sync.DriveAppData
import `in`.onpy.lightview.engine.user.UserData
import `in`.onpy.lightview.engine.user.db.UserDatabase
import `in`.onpy.lightview.engine.work.Activity
import `in`.onpy.lightview.engine.work.Derivations
import `in`.onpy.lightview.engine.work.WorkAttempts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * The engine's status as the app follows it: the status feed shared by every collector
 * ([status]), and the library's state judged from it, the device and the budget
 * ([libraryStatus]).
 */
internal class EngineStatusFlows(
    private val context: Context,
    statusFeed: StatusFeed,
    private val library: Library,
    private val drive: DriveAccess,
    private val health: Health,
    private val budget: () -> DownloadBudget,
    private val isMeteredNetwork: () -> Boolean,
    scope: CoroutineScope,
    private val clock: Clock,
) {
    /**
     * The library's state as the app shows it, judged in core ([LibraryStatus.of]) from
     * the status feed, the device and the budget: at most once a second, like [status].
     * The checks Library health counts are judged at most once a minute, the device's
     * conditions read again every [RESAMPLE].
     */
    fun libraryStatus(): Flow<LibraryStatus> {
        var changes = 0L
        var failingChecks = 0
        var checkedAt = Instant.MIN
        // The charger, the network, the budget's day and the checks are read, not watched:
        // a tick reads them again even when nothing else changes.
        val ticks =
            flow {
                while (true) {
                    emit(Unit)
                    delay(RESAMPLE.toMillis())
                }
            }
        return combine(
            status,
            library.changes().map { ++changes }.onStart { emit(0) },
            drive.account,
            ticks,
        ) { s, generation, account, _ ->
            if (Duration.between(checkedAt, clock.instant()) >= CHECKS_EVERY) {
                failingChecks = health.checks().count { it.severity == Severity.NeedsYou && !it.ignored }
                checkedAt = clock.instant()
            }
            withContext(Dispatchers.IO) {
                LibraryStatus.of(
                    StatusFacts(
                        signedIn = account != null,
                        paused = s.settings.downloadsPaused,
                        storagePaused = s.storagePaused,
                        indexing = s.indexing,
                        detailsLeft = s.folders.sumOf { it.pendingMetadata },
                        downloadingPreviews = s.downloadingPreviews,
                        previewsLeft = s.folders.sumOf { it.pendingMasters },
                        thumbnailsLeft = s.folders.sumOf { it.pendingThumbnails },
                        tilesWaiting = s.folders.sumOf { it.tilesWaitingForMaster },
                        budgetLeftBytes = budget().roomToday(),
                        onCharger = context.isOnPower(),
                        chargerRequired = s.settings.mastersWhileChargingOnly,
                        onWifi = !isMeteredNetwork(),
                        mobileDataAllowed = s.settings.mobileData == MobileData.Everything,
                        lastCheck = s.folders.mapNotNull { it.lastScan?.finishedAt }.maxOrNull(),
                        nextCheck = s.nextDailyRunAt,
                        usedTodayBytes = s.downloadedTodayBytes,
                        needsOwner = failingChecks + s.unlistedFolders.toInt() + s.folders.count { it.heldMissing > 0 },
                        libraryGeneration = generation,
                        choicesGeneration = s.choicesGeneration,
                    ),
                )
            }
        }
    }

    val status: Flow<EngineStatus> =
        flow {
            // Waiting here instead of conflating holds the status queries back too: each
            // catalog flow coalesces its notifications until the next status is wanted.
            statusFeed.flow().distinctUntilChanged().collect {
                emit(it)
                delay(1_000)
            }
        }.shareIn(scope, SharingStarted.WhileSubscribed(5_000), replay = 1)

    private companion object {
        val CHECKS_EVERY: Duration = Duration.ofMinutes(1)

        val RESAMPLE: Duration = Duration.ofSeconds(30)
    }
}
