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
 * Space Light View takes on the phone, measured from its files in no-backup storage
 * ([root]) and the original cache ([originals]), for Settings › Storage and the
 * diagnostics report.
 */
internal class PhoneStorage(private val root: File, private val originals: Originals) {
    /**
     * Space the app takes on the phone, by what it holds: kept master previews,
     * thumbnails, the photo details downloaded from the cloud (header blocks and tag
     * dumps, in the kept store), the catalog built from them, everything else (the
     * user's choices, settings), and the original cache. Measured from the files.
     */
    suspend fun use(): StorageUse =
        withContext(Dispatchers.IO) {
            val previews = sizeOf(LocalFiles(root).masters)
            val thumbnails = sizeOf(LocalFiles(root).thumbnails)

            fun database(name: String) =
                root
                    .listFiles { file ->
                        file.name == name || file.name.startsWith("$name-")
                    }.orEmpty()
                    .sumOf { it.length() }
            val details = database("kept.db")
            val catalog = database("catalog.db")
            StorageUse(
                previewBytes = previews,
                thumbnailBytes = thumbnails,
                detailBytes = details,
                catalogBytes = catalog,
                otherBytes = sizeOf(root) - previews - thumbnails - details - catalog,
                originalCacheBytes = originals.cachedBytes(),
            )
        }

    private fun sizeOf(dir: File): Long = dir.walkBottomUp().filter { it.isFile }.sumOf { it.length() }

    /** Empties the original cache, which costs only downloads again; the bytes it freed. */
    suspend fun clearOriginalCache(): Long =
        withContext(Dispatchers.IO) {
            originals.cachedBytes().also { originals.clear() }
        }
}

/** What [PhoneStorage.use] measured, in bytes. */
data class StorageUse(
    val previewBytes: Long,
    val thumbnailBytes: Long,
    val detailBytes: Long,
    val catalogBytes: Long,
    /** Everything else: the user's albums and choices, settings. */
    val otherBytes: Long,
    val originalCacheBytes: Long,
)
