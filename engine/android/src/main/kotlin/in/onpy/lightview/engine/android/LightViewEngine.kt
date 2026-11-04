// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Uri
import android.os.StatFs
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.util.Log
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkManager
import `in`.onpy.lightview.engine.android.preview.AndroidPreviewCodec
import `in`.onpy.lightview.engine.android.preview.PlayableOriginal
import `in`.onpy.lightview.engine.android.preview.Playback
import `in`.onpy.lightview.engine.android.preview.SourceDescriptors
import `in`.onpy.lightview.engine.android.preview.VideoFrames
import `in`.onpy.lightview.engine.android.source.DocumentTreeSource
import `in`.onpy.lightview.engine.android.source.MissingConfigSource
import `in`.onpy.lightview.engine.android.source.RcloneSource
import `in`.onpy.lightview.engine.android.work.IndexWork
import `in`.onpy.lightview.engine.android.work.PreviewWork
import `in`.onpy.lightview.engine.android.work.ResumeWork
import `in`.onpy.lightview.engine.android.work.TRANSFER_JOB_PASS
import `in`.onpy.lightview.engine.android.work.TransferJobs
import `in`.onpy.lightview.engine.android.work.UserJobs
import `in`.onpy.lightview.engine.android.work.WorkNotification
import `in`.onpy.lightview.engine.android.work.indexProgress
import `in`.onpy.lightview.engine.android.work.previewProgress
import `in`.onpy.lightview.engine.budget.DownloadBudget
import `in`.onpy.lightview.engine.budget.MeteredMediaSource
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.db.Library_source
import `in`.onpy.lightview.engine.diagnostics.DiagnosticsReport
import `in`.onpy.lightview.engine.io.LocalFiles
import `in`.onpy.lightview.engine.io.LocalStorage
import `in`.onpy.lightview.engine.io.StorageFull
import `in`.onpy.lightview.engine.io.readBytesUpTo
import `in`.onpy.lightview.engine.kept.KeptContent
import `in`.onpy.lightview.engine.kept.db.KeptDatabase
import `in`.onpy.lightview.engine.metadata.GeoPoint
import `in`.onpy.lightview.engine.metadata.MediaRules
import `in`.onpy.lightview.engine.metadata.MetadataProcessor
import `in`.onpy.lightview.engine.metadata.ProcessReport
import `in`.onpy.lightview.engine.metadata.StopReason
import `in`.onpy.lightview.engine.metadata.TagReader
import `in`.onpy.lightview.engine.places.PlaceProcessor
import `in`.onpy.lightview.engine.preview.MasterReport
import `in`.onpy.lightview.engine.preview.PreviewFiles
import `in`.onpy.lightview.engine.preview.PreviewProcessor
import `in`.onpy.lightview.engine.preview.Previews
import `in`.onpy.lightview.engine.preview.ThumbnailReport
import `in`.onpy.lightview.engine.scan.ScanReport
import `in`.onpy.lightview.engine.scan.ScanStatus
import `in`.onpy.lightview.engine.scan.Scanner
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.RcloneConfigCheck
import `in`.onpy.lightview.engine.source.ReadPattern
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.check
import `in`.onpy.lightview.engine.user.UserData
import `in`.onpy.lightview.engine.user.db.UserDatabase
import `in`.onpy.lightview.engine.work.Activity
import `in`.onpy.lightview.engine.work.WorkAttempts
import `in`.onpy.lightview.engine.work.WorkTargets
import `in`.onpy.lightview.engine.work.nameOf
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
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * The library engine as seen by the app: folders, indexing, status and [timeline].
 *
 * One instance per process, created with [create] and owned by the app's
 * `Application` ([EngineHost]); the catalog has a single writer, and index passes are
 * serialised so the daily job and "Index now" never scan a folder twice at once.
 *
 * @example
 *   val engine = LightViewEngine.create(context) // off the main thread: opens databases
 *   engine.addFolder(treeUriFromPicker)          // persists read-only access, starts indexing
 *   engine.status().collect { render(it) }
 */
class LightViewEngine internal constructor(
    private val context: Context,
    private val database: CatalogDatabase,
    private val kept: KeptDatabase,
    user: UserDatabase,
    private val settingsStore: SettingsStore,
    private val workManager: WorkManager,
    /** Schedules user-initiated jobs; tests pass one that declines, so WorkManager runs the work. */
    private val userJobs: UserJobs =
        UserJobs {
            kind,
            settings,
            bytes,
            ->
            TransferJobs.schedule(context, kind, settings, bytes)
        },
    private val resolver: ContentResolver = context.contentResolver,
    private val grants: UriGrants = ResolverUriGrants(context),
    /** Timestamps only; calendar days follow the device's zone at the time of use. */
    private val clock: Clock = Clock.systemUTC(),
    // Masters are kept, as they cost a download; thumbnails are rebuildable.
    private val files: PreviewFiles =
        LocalFiles(context.noBackupFilesDir).let { PreviewFiles(it.masters, it.thumbnails) },
) {
    private val indexLock = Mutex()

    /** One master pass at a time, whichever started it: a worker, a job, or the open app. */
    private val mastersLock = Mutex()

    /** The user's choices; [recover] brings its copy in the catalog up to date. */
    private val userData = UserData(user, database, clock)

    /**
     * Why the latest background pass paused for storage, or null when it did not; set
     * by every index and preview pass, so it clears on the first pass that finds space.
     */
    private val storagePause = MutableStateFlow<StorageFull?>(null)

    private val statusFeed =
        StatusFeed(database, kept, settingsStore, workManager, ::previewsSince, storagePause.map { it != null })
    private val descriptors = SourceDescriptors(context.getSystemService(StorageManager::class.java))

    /** Failed attempts of metadata and master work. */
    private val attempts = WorkAttempts(database, clock)

    /** The volume the kept stores, previews and catalog live on; background work pauses when it runs low. */
    private val storage = LocalStorage({ StatFs(context.noBackupFilesDir.path).availableBytes })

    /** Background runs, how the process ended, and health checks, for the Reliability page. */
    val reliability =
        Reliability(
            context,
            database,
            clock,
            remotesWithoutOwnClient = { rclone.remotesWithoutOwnClient() },
            budgetSpent = { budget(settingsStore.current().dailyBudgetBytes).roomToday() == 0L },
            storagePaused = { storagePause.value },
        )

    /** What the pipeline is doing now, file by file, for the app's Activity page. */
    val activity = Activity(clock) { Log.i(AndroidPreviewCodec.PERF_TAG, it) }

    private val originals =
        Originals(
            File(context.cacheDir, "originals"),
            File(context.cacheDir, "shared"),
            resolver,
            activity,
        ) { settingsStore.current().originalCacheBytes }
    private val previews =
        PreviewProcessor(
            database,
            kept,
            files,
            AndroidPreviewCodec(descriptors, VideoFrames(context)),
            clock,
            attempts,
            activity,
            storage = storage,
        )
    private val onDemand = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val reads =
        OwnerReads(
            context,
            database,
            kept,
            files,
            previews,
            originals,
            ::ownerSource,
            mobileData = { live.value.mobileData },
            isMetered = ::isMeteredNetwork,
        )

    /** Guards [visibleRequest], which the UI thread and settings changes both replace or cancel. */
    private val visibleLock = Any()
    private var visibleRequest: Job? = null

    /**
     * The notification while previews of what is on screen download, kept across the
     * requests a scrolling user makes so it does not flicker; under [visibleLock].
     */
    private var visibleNotification: WorkNotification? = null
    private var visibleDismiss: Job? = null

    /**
     * The user's settings as the store last emitted them; running work checks them before
     * each file, so a pause or a switch to mobile data stops it at once. Only the store
     * writes them: every change goes through [updateSettings].
     */
    private val live: StateFlow<EngineSettings> =
        settingsStore.settings.stateIn(onDemand, SharingStarted.Eagerly, EngineSettings())

    private val settingsLock = Mutex()

    init {
        recover()
    }

    /**
     * Brings the stores back to a consistent state after the previous process, before any
     * work runs: anything open when a process dies is closed here, never left to a pass.
     */
    private fun recover() {
        // The catalog's copy of the user's choices, which a rebuild or a restore leaves behind.
        userData.syncMirror()
        // Attempts and download reservations still open died with the previous process.
        attempts.closeInterrupted()
        budget(Long.MAX_VALUE).closeInterrupted()
        // The stages' current versions, so status counts are right before any pass runs.
        WorkTargets.metadata(database, TagReader.EXTRACTOR_VERSION, MediaRules.RULES_VERSION)
        WorkTargets.thumbnails(database, Previews.THUMB_VERSION)
        // Kept data from before content IDs, mapped by fingerprint: local and idempotent,
        // slow only once (about a second per thousand files).
        onDemand.launch { KeptContent(kept).backfill() }
        onDemand.launch { reliability.recordExits() }
        // The schedule follows the settings even if a process died between a change and
        // its effects: periodic passes with the current rules, and a timed pause's resume.
        onDemand.launch {
            val settings = settingsStore.current()
            IndexWork.schedulePeriodic(workManager, settings, ExistingPeriodicWorkPolicy.UPDATE)
            val until = settings.pausedUntil ?: return@launch
            // A timed pause whose resume job did not run (the app was closed, Doze) ends now.
            if (until.isAfter(clock.instant())) {
                ResumeWork.schedule(workManager, Duration.between(clock.instant(), until))
            } else {
                updateSettings { it.copy(downloadsPaused = false, pausedUntil = null) }
            }
        }
    }

    /**
     * Whether background downloads may continue now: not paused, and on a network the
     * user allows. Checked before each file, so a pause or a switch to mobile data
     * stops running work at once, not when its pass ends.
     */
    private fun backgroundAllowed(): Boolean =
        live.value.let {
            !it.downloadsPaused &&
                !(it.backgroundNeedsUnmetered && isMeteredNetwork())
        }

    /**
     * Whether the preview scope is still the one a pass started under ([started]); a
     * pass checks before each file, so a narrower scope stops it at once.
     */
    private fun sameScope(started: EngineSettings) = live.value.previewScope == started.previewScope

    private fun previewsSince(settings: EngineSettings) =
        settings.previewScope.since(LocalDateTime.now(clock.withZone(ZoneId.systemDefault())))

    /** Read-only views of the catalog for browsing. */
    val timeline = Timeline(database, files)

    /** Files the pipeline is retrying, set aside or cannot use; retrying starts work for them. */
    val problems =
        Problems(database, kept, files, attempts.maxAttempts, previews::retryMasters) {
            val settings = settingsStore.current()
            // Details and previews only: syncing files again lists no folder.
            if (!settings.downloadsPaused) withContext(Dispatchers.IO) { queueWorkAgain(settings) }
        }

    /** The user's marks and albums, and their export and import. */
    val choices = Choices(database, userData, resolver, clock)

    /** Full backups and restoring them. */
    val backups = Backups(context, LocalFiles(context.noBackupFilesDir), choices, resolver, clock)

    /** The imported rclone config, for folders read without RSAF. */
    private val rclone = Rclone(RcloneConfigStore(File(context.noBackupFilesDir, "rclone.conf.enc")))

    /** Reads the bundled place table (about 15 MB in memory); each index pass loads it at most once. */
    private fun loadPlaces() = context.bundledPlaces()

    internal val playback =
        Playback(descriptors, activity, locate = { assetId ->
            database.previewQueries.contentOf(assetId).executeAsOneOrNull()?.let { content ->
                PlayableOriginal(nameOf(content.locator), content.size, content.motion_video_length) {
                    ownerSource(content.source_id).open(content.locator, ReadPattern.Sequential)
                }
            }
        })

    /**
     * Adds a folder chosen with `ACTION_OPEN_DOCUMENT_TREE` and starts indexing it.
     *
     * Only read access is persisted, even though the picker also grants write.
     * Picking a folder already in the library re-persists its grant and indexes it
     * again; this is how access is restored after it was revoked.
     */
    suspend fun addFolder(treeUri: Uri): AddFolderResult {
        try {
            grants.persistRead(treeUri)
        } catch (_: SecurityException) {
            return AddFolderResult.GrantRejected
        }
        val result =
            withContext(Dispatchers.IO) {
                val root = treeUri.toString()
                // A provider query; never made while holding the catalog's write lock.
                val name = displayNameOf(treeUri)
                database.transactionWithResult<AddFolderResult> {
                    database.librarySourceQueries.byRoot(SOURCE_KIND_SAF, root).executeAsOneOrNull()?.let {
                        return@transactionWithResult AddFolderResult.AlreadyAdded(it)
                    }
                    database.librarySourceQueries.insert(SOURCE_KIND_SAF, root, name, clock.millis())
                    AddFolderResult.Added(database.librarySourceQueries.lastInsertedId().executeAsOne())
                }
            }
        indexNow()
        return result
    }

    /**
     * Reads an `rclone.conf` the user picked (once, read-only) and keeps it, encrypted,
     * when it has a usable remote; see [RcloneConfigCheck] for what is usable. Files
     * larger than 1 MiB are refused: a config is a few kilobytes.
     */
    suspend fun importRcloneConfig(file: Uri): RcloneImportResult =
        withContext(Dispatchers.IO) {
            val text =
                try {
                    resolver.openInputStream(file)?.use { input ->
                        val bytes = input.readBytesUpTo(MAX_CONFIG_BYTES + 1)
                        if (bytes.size >
                            MAX_CONFIG_BYTES
                        ) {
                            return@withContext RcloneImportResult.Invalid(
                                "This file is too large to be an rclone config.",
                            )
                        }
                        bytes.decodeToString()
                    } ?: return@withContext RcloneImportResult.Unreadable("The file could not be opened.")
                } catch (e: IOException) {
                    return@withContext RcloneImportResult.Unreadable(e.message ?: "The file could not be read.")
                } catch (e: SecurityException) {
                    return@withContext RcloneImportResult.Unreadable(e.message ?: "No access to the file.")
                }
            when (val result = rclone.import(text)) {
                is RcloneConfigCheck.Result.Valid -> {
                    RcloneImportResult.Imported(result.remotes, RcloneConfigCheck.driveClients(text))
                }

                is RcloneConfigCheck.Result.Invalid -> {
                    RcloneImportResult.Invalid(result.reason)
                }
            }
        }

    /** The usable remotes of the imported rclone config; empty when there is none. */
    suspend fun rcloneRemotes(): List<String> = withContext(Dispatchers.IO) { rclone.remotes() }

    /** Which Google client each Drive remote of the imported config uses, without revealing it. */
    suspend fun rcloneClients(): List<String> = withContext(Dispatchers.IO) { rclone.driveClients() }

    /**
     * Adds [path] inside [remote] (from [rcloneRemotes]) as a library folder read through
     * the built-in rclone, and starts indexing it. The folder is listed once first, so a
     * wrong path or a lost connection is reported now rather than as an empty library.
     */
    suspend fun addRcloneFolder(remote: String, path: String): AddFolderResult {
        val result =
            withContext(Dispatchers.IO) {
                if (remote !in rclone.remotes() ||
                    !rclone.ensureLoaded()
                ) {
                    return@withContext AddFolderResult.RemoteUnusable
                }
                val root = "$remote:${path.trim().trim('/')}"
                RcloneSource(root).check()?.let { return@withContext AddFolderResult.FolderUnreadable(it) }
                database.transactionWithResult<AddFolderResult> {
                    database.librarySourceQueries.byRoot(SOURCE_KIND_RCLONE, root).executeAsOneOrNull()?.let {
                        return@transactionWithResult AddFolderResult.AlreadyAdded(it)
                    }
                    database.librarySourceQueries.insert(SOURCE_KIND_RCLONE, root, root, clock.millis())
                    AddFolderResult.Added(database.librarySourceQueries.lastInsertedId().executeAsOne())
                }
            }
        if (result is AddFolderResult.Added || result is AddFolderResult.AlreadyAdded) indexNow()
        return result
    }

    /**
     * Removes a folder and its catalog entries, and what gave access to it: the
     * persisted grant of an RSAF folder, or the rclone config once no rclone folder is
     * left. Does not wait for a running index pass, which skips folders removed while
     * it runs.
     */
    suspend fun removeFolder(sourceId: Long): RemoveFolderResult {
        val removed =
            withContext(Dispatchers.IO) {
                database.transactionWithResult<Library_source?> {
                    val source = database.librarySourceQueries.byId(sourceId).executeAsOneOrNull()
                    if (source != null) {
                        database.librarySourceQueries.deleteAssetsOf(sourceId)
                        database.librarySourceQueries.delete(sourceId)
                    }
                    source
                }
            } ?: return RemoveFolderResult.NotFound
        when (removed.kind) {
            // Folder roots are unique, so no other folder relies on this grant.
            SOURCE_KIND_SAF -> {
                grants.release(Uri.parse(removed.root))
            }

            SOURCE_KIND_RCLONE -> {
                withContext(Dispatchers.IO) {
                    val others =
                        database.librarySourceQueries
                            .all()
                            .executeAsList()
                            .any { it.kind == SOURCE_KIND_RCLONE }
                    if (!others) rclone.forget()
                }
            }
        }
        return RemoveFolderResult.Removed
    }

    /** Hidden files are never deleted and keep their user data. */
    suspend fun resolveHeldSweep(sourceId: Long, hide: Boolean): Long =
        withContext(Dispatchers.IO) { Scanner(database, clock).resolveHeldSweep(sourceId, hide) }

    /**
     * Starts indexing now, as a user-initiated job that runs until the library is
     * indexed (Android 14+; an expedited pass before). Call from the visible app.
     */
    suspend fun indexNow() = runIndexJob(TransferJobs.Kind.Index, fresh = true)

    /**
     * Reads the details of files already listed, without listing folders again: for
     * files that have waited, when a fresh listing would only delay them. Call from the
     * visible app.
     */
    suspend fun readDetailsNow() = runIndexJob(TransferJobs.Kind.Details, fresh = false)

    // Asking for work is asking for downloads, so it also ends a pause.
    private suspend fun resumed() = updateSettings { it.copy(downloadsPaused = false, pausedUntil = null) }

    private suspend fun runIndexJob(kind: TransferJobs.Kind, fresh: Boolean) {
        val settings = resumed()
        val pending = withContext(Dispatchers.IO) { database.assetMetadataQueries.progress().executeAsList() }
        val estimate = pending.sumOf { it.pending ?: 0L } * TYPICAL_HEADER_BYTES
        if (!userJobs.schedule(kind, settings, estimate)) IndexWork.runNow(workManager, settings, fresh)
    }

    /**
     * Downloads every preview in the user's scope now, whatever the charging setting,
     * as a user-initiated job (Android 14+; an expedited pass before). The daily limit
     * still applies. Call from the visible app.
     */
    suspend fun downloadPreviewsNow() {
        val settings = resumed()
        val estimate = previewEstimates().first { it.scope == settings.previewScope }.downloadBytes
        val room = budget(settings.dailyBudgetBytes).roomToday()
        if (!userJobs.schedule(TransferJobs.Kind.Previews, settings, minOf(estimate, room))) {
            PreviewWork.runNow(workManager, settings)
        }
    }

    /**
     * Index passes until nothing is left or the source fails, for a user-initiated job;
     * [notification] shows their progress. The first pass walks [walks]; later ones
     * resume only walks it left unfinished.
     *
     * @return true when a source failure that may pass stopped it, so the job is retried.
     */
    internal suspend fun indexUntilDone(notification: WorkNotification, walks: Walks): Boolean =
        coroutineScope {
            val progress = launch { status().collect { notification.show(indexProgress(it)) } }
            var next = walks
            var result: IndexResult
            do {
                result = indexAll(deadline = clock.instant().plus(TRANSFER_JOB_PASS), next)
                if (next is Walks.Since) next = Walks.Due
            } while (result.moreWork && !result.sourceFailed && backgroundAllowed())
            progress.cancel()
            result.sourceFailed
        }

    /** Preview passes until nothing is left, the budget is spent, or the source fails; as [indexUntilDone]. */
    internal suspend fun fetchMastersUntilDone(notification: WorkNotification): Boolean {
        var result: PreviewPassResult
        do {
            result =
                fetchMasters(clock.instant().plus(TRANSFER_JOB_PASS)) { kept, bytes ->
                    notification.show(previewProgress(context, kept, bytes))
                }
        } while (result.moreWork && !result.sourceFailed && backgroundAllowed())
        return result.sourceFailed
    }

    /**
     * Works on the library while the app is on screen: short metadata and preview
     * passes side by side, then a pause when nothing is left. Taking turns, previews
     * stopped for minutes at a time while a backlog of details was read; side by side,
     * each photo gets its preview as soon as its details are in. It never walks
     * folders: listing runs on the schedule or when the user asks, not each time the
     * app starts. The open app has no job quota, so this is the surest window Android
     * gives. Previews follow the charging setting. Cancel it when the app leaves the
     * screen; work it leaves is queued for background passes.
     */
    suspend fun workWhileOpen() {
        var moreWork = false
        try {
            while (true) {
                if (!backgroundAllowed()) {
                    delay(OPEN_IDLE)
                    continue
                }
                val deadline = clock.instant().plus(OPEN_PASS)
                val (index, masters) =
                    coroutineScope {
                        val masters =
                            if (!live.value.mastersWhileChargingOnly ||
                                context.isOnPower()
                            ) {
                                async { fetchMasters(deadline) }
                            } else {
                                null
                            }
                        indexAll(deadline, Walks.None) to masters?.await()
                    }
                moreWork = index.moreWork || masters?.moreWork == true
                if (!moreWork || index.sourceFailed || masters?.sourceFailed == true) delay(OPEN_IDLE)
            }
        } finally {
            if (moreWork) withContext(NonCancellable) { continueIndexing() }
        }
    }

    /** The user's settings now, read from the store, so current even at startup. */
    suspend fun settings(): EngineSettings = settingsStore.current()

    /**
     * Changes the user's settings with [change], then applies what changed to the work
     * (see [applySettingsChange]). Every writer goes through here, so no change skips its
     * effects.
     *
     * @return the settings now in force.
     * @throws IllegalArgumentException for values [EngineSettings] refuses (a budget of 0);
     *   the boundary validates the user's input first.
     */
    suspend fun updateSettings(change: (EngineSettings) -> EngineSettings): EngineSettings =
        settingsLock.withLock {
            val before = settingsStore.current()
            val after = settingsStore.update(change)
            withContext(Dispatchers.IO) { applySettingsChange(before, after) }
            after
        }

    /**
     * Applies a settings change to the work: new network or charging rules reschedule the
     * periodic and waiting passes; a pause cancels downloads, and a resume queues index
     * and preview work again; a wider preview scope queues previews; a timed pause
     * schedules its resume. The resume job is cancelled last, as it may be the caller.
     */
    private fun applySettingsChange(before: EngineSettings, after: EngineSettings) {
        val constraintsChanged =
            after.mobileData != before.mobileData || after.mastersWhileChargingOnly != before.mastersWhileChargingOnly
        if (constraintsChanged) {
            IndexWork.schedulePeriodic(workManager, after, ExistingPeriodicWorkPolicy.UPDATE)
            IndexWork.updateWaiting(workManager, after)
        }
        if (after.downloadsPaused) {
            if (!before.downloadsPaused) {
                synchronized(visibleLock) { visibleRequest?.cancel() }
                PreviewWork.cancel(workManager)
            }
        } else {
            if (before.downloadsPaused) queueWorkAgain(after)
            val stricter =
                (after.backgroundNeedsUnmetered && !before.backgroundNeedsUnmetered) ||
                    (after.mastersWhileChargingOnly && !before.mastersWhileChargingOnly)
            // A running preview pass is replaced only when the rules got stricter (it may be
            // downloading on a network or battery just excluded); passes under an old scope
            // stop before their next file (sameScope), and a follow-up uses the new one.
            if (constraintsChanged && (stricter || !PreviewWork.isRunning(workManager))) {
                enqueuePreviewsIfPending(after, ExistingWorkPolicy.REPLACE)
            } else if (constraintsChanged || after.previewScope != before.previewScope) {
                enqueuePreviewsIfPending(after, ExistingWorkPolicy.KEEP)
            }
        }
        if (after.pausedUntil != before.pausedUntil) {
            after.pausedUntil?.let { ResumeWork.schedule(workManager, Duration.between(clock.instant(), it)) }
                ?: ResumeWork.cancel(workManager)
        }
    }

    /** Queues index work (details and previews, no listing) and previews: after a resume, or to sync files again. */
    private fun queueWorkAgain(settings: EngineSettings) {
        IndexWork.runNow(workManager, settings, fresh = false)
        enqueuePreviewsIfPending(settings, ExistingWorkPolicy.KEEP)
    }

    /** Queues another pass to continue metadata work left by the current one, unless paused. */
    suspend fun continueIndexing() {
        val settings = settingsStore.current()
        if (!settings.downloadsPaused) IndexWork.continueLater(workManager, settings)
    }

    /** Whether the user paused background downloads; read from the store, so current even at startup. */
    suspend fun downloadsPaused(): Boolean = settingsStore.current().downloadsPaused

    /** Photos are read whole, videos only for one frame. */
    suspend fun previewEstimates(): List<PreviewEstimate> =
        withContext(Dispatchers.IO) {
            val masterBytes =
                kept.keptQueries
                    .masterAverage()
                    .executeAsOne()
                    .avg ?: TYPICAL_MASTER_BYTES
            PreviewScope.entries.map { scope ->
                val due =
                    database.previewQueries
                        .masterEstimate(
                            previewsSince(live.value.copy(previewScope = scope)),
                        ).executeAsOne()
                PreviewEstimate(
                    scope = scope,
                    items = due.items,
                    downloadBytes = due.photo_bytes + due.videos * TYPICAL_VIDEO_FRAME_BYTES,
                    storageBytes = (due.items * masterBytes).toLong(),
                )
            }
        }

    /** Call on an IO thread: it queries the catalog. */
    private fun enqueuePreviewsIfPending(settings: EngineSettings, policy: ExistingWorkPolicy) {
        if (database.previewQueries.anyPendingMaster(previewsSince(settings)).executeAsOne()) {
            PreviewWork.enqueue(
                workManager,
                settings,
                policy,
            )
        }
    }

    /** Queues another preview pass to continue where the current one stopped. */
    suspend fun continuePreviews() = PreviewWork.continueLater(workManager, settingsStore.current())

    /**
     * One master pass, called by the preview worker: fetches masters, newest first,
     * within today's budget, until [deadline]. [onProgress] receives the masters kept
     * and bytes read so far.
     *
     * @return [PreviewPassResult.moreWork] when the deadline cut the pass short.
     */
    suspend fun fetchMasters(
        deadline: Instant,
        onProgress: (kept: Int, bytes: Long) -> Unit = { _, _ -> },
    ): PreviewPassResult =
        mastersLock.withLock {
            fetchMastersNow(deadline, onProgress)
        }

    private suspend fun fetchMastersNow(
        deadline: Instant,
        onProgress: (kept: Int, bytes: Long) -> Unit,
    ): PreviewPassResult =
        withContext(Dispatchers.IO) {
            pausingForStorage({ PreviewPassResult(listOf(MasterReport(stop = StopReason.LocalResource(it)))) }) {
                fetchEachFolder(deadline, onProgress)
            }
        }

    private suspend fun fetchEachFolder(
        deadline: Instant,
        onProgress: (kept: Int, bytes: Long) -> Unit,
    ): PreviewPassResult {
        val settings = settingsStore.current()
        val budget = budget(settings.dailyBudgetBytes)
        // Totals of folders already finished; the current folder reports its own as it goes.
        var kept = 0
        var bytes = 0L
        val reports =
            database.librarySourceQueries.all().executeAsList().map { source ->
                previews
                    .fetchMasters(
                        source.id,
                        sourceAt(source.kind, source.root),
                        budget,
                        since = previewsSince(settings),
                        shouldContinue = {
                            reads.awaitIdle()
                            clock.instant() < deadline && backgroundAllowed() && sameScope(settings)
                        },
                        onProgress = { onProgress(kept + it.kept, bytes + it.bytesRead) },
                    ).also {
                        kept += it.kept
                        bytes += it.bytesRead
                    }
            }
        return PreviewPassResult(reports)
    }

    /**
     * Tells the engine which items are on screen. Items still visible half a second
     * later get their masters first, within the daily budget, the mobile-data setting
     * and the preview scope, but regardless of charging; a newer call replaces the
     * request. While they download, the work notification says so, lingering briefly
     * between requests so scrolling does not make it flicker.
     */
    fun requestVisible(assetIds: List<String>) =
        synchronized(visibleLock) {
            visibleRequest?.cancel()
            visibleRequest =
                if (assetIds.isEmpty()) {
                    null
                } else {
                    onDemand.launch {
                        delay(VISIBLE_DELAY_MILLIS)
                        if (!backgroundAllowed()) return@launch
                        val settings = settingsStore.current()
                        val budget = budget(settings.dailyBudgetBytes)
                        // A pause, a switch to mobile data or another preview scope stops the
                        // fetch before its next item; the processor pauses for storage itself.
                        try {
                            previews.fetchMastersFor(
                                assetIds,
                                ::sourceOf,
                                budget,
                                since = previewsSince(settings),
                                shouldContinue = {
                                    reads.awaitIdle()
                                    backgroundAllowed() && sameScope(settings)
                                },
                                onProgress = { report ->
                                    if (report.kept > 0) {
                                        showVisibleProgress(
                                            "On screen: " +
                                                previewProgress(context, report.kept, report.bytesRead),
                                        )
                                    }
                                },
                            )
                        } finally {
                            dismissVisibleProgressLater()
                        }
                    }
                }
        }

    private fun showVisibleProgress(line: String) {
        val notification =
            synchronized(visibleLock) {
                visibleDismiss?.cancel()
                visibleDismiss = null
                visibleNotification
                    ?: WorkNotification(context, WorkNotification.Part.Previews).also { visibleNotification = it }
            }
        notification.show(line)
    }

    /** Removes the on-screen notification unless another request downloads within [VISIBLE_LINGER_MILLIS]. */
    private fun dismissVisibleProgressLater() =
        synchronized(visibleLock) {
            if (visibleNotification == null) return@synchronized
            visibleDismiss?.cancel()
            visibleDismiss =
                onDemand.launch {
                    delay(VISIBLE_LINGER_MILLIS)
                    synchronized(visibleLock) {
                        // A download that started meanwhile replaced or cleared this job.
                        if (visibleDismiss !== coroutineContext[Job]) return@synchronized
                        visibleNotification?.dismiss()
                        visibleNotification = null
                        visibleDismiss = null
                    }
                }
        }

    /**
     * Space the app takes on the phone, by what it holds: kept master previews,
     * thumbnails, the photo details downloaded from the cloud (header blocks and tag
     * dumps, in the kept store), the catalog built from them, everything else (the
     * user's choices, settings), and the original cache. Measured from the files.
     */
    suspend fun storage(): StorageUse =
        withContext(Dispatchers.IO) {
            val root = context.noBackupFilesDir
            val previews = sizeOf(LocalFiles(root).masters)
            val thumbnails = sizeOf(LocalFiles(root).thumbnails)

            // A database with its journal and WAL files beside it.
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

    /**
     * A plain-text report of the library's and the device's state for the user to
     * share, with no file or folder names (see [DiagnosticsReport]).
     */
    suspend fun diagnostics(): String {
        val settings = settingsStore.current()
        return diagnosticsReport(
            context,
            database,
            reliability,
            settings,
            storage(),
            previewsSince(settings),
            clock.instant(),
        )
    }

    /**
     * Library folder [sourceId] for the user's reads: counted in today's usage, never
     * limited. Background reads use [sourceOf] and reserve their bytes instead.
     */
    private fun ownerSource(sourceId: Long): MediaSource =
        MeteredMediaSource(sourceOf(sourceId), budget(Long.MAX_VALUE))

    private fun sourceOf(sourceId: Long): MediaSource {
        val source = database.librarySourceQueries.byId(sourceId).executeAsOne()
        return sourceAt(source.kind, source.root)
    }

    /** The source for a library folder: RSAF's document tree, or the built-in rclone. */
    private fun sourceAt(kind: String, root: String): MediaSource =
        when (kind) {
            SOURCE_KIND_RCLONE -> if (rclone.ensureLoaded()) RcloneSource(root) else MissingConfigSource
            else -> DocumentTreeSource(resolver, Uri.parse(root))
        }

    /** Today's budget; days follow the device's zone at the time of use. */
    private fun budget(dailyLimitBytes: Long) =
        DownloadBudget(database, dailyLimitBytes, clock.withZone(ZoneId.systemDefault()))

    private fun isMeteredNetwork() = context.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered

    /**
     * Live status, shared by every collector: emits on catalog changes (including each
     * committed batch), settings and work state; bursts are conflated, and repeats of
     * the same status are not emitted.
     */
    fun status(): Flow<EngineStatus> = sharedStatus

    private val sharedStatus =
        statusFeed
            .flow()
            .conflate()
            .distinctUntilChanged()
            .shareIn(onDemand, SharingStarted.WhileSubscribed(5_000), replay = 1)

    /**
     * One index pass, called by the index worker: walks every library folder that
     * needs it (a walk in progress resumes; see [Scanner.needsWalk]), then reads
     * metadata for new and changed files within today's download budget, then names
     * places and derives thumbnails locally.
     *
     * A folder whose grant was revoked or whose listing fails is recorded as such in
     * its scan run; the other folders are still processed. Walking and metadata stop
     * at [deadline] so the pass ends inside WorkManager's execution window.
     *
     * Nothing runs while the phone's storage is below [LocalStorage.floorBytes], and
     * the pass stops when it runs low or a write finds it full; see [storagePause].
     *
     * @param walks which folders to walk before reading metadata.
     * @return what happened; [IndexResult.moreWork] means the deadline cut the pass
     *   short and another should follow.
     */
    suspend fun indexAll(deadline: Instant = Instant.MAX, walks: Walks = Walks.Since(clock.instant())): IndexResult =
        indexLock.withLock {
            withContext(Dispatchers.IO) {
                pausingForStorage({ IndexResult(emptyList(), emptyList(), emptyList(), paused = it) }) {
                    indexNow(deadline, walks)
                }
            }
        }

    private suspend fun indexNow(deadline: Instant, walks: Walks): IndexResult {
        val scanner = Scanner(database, clock, activity = activity)
        val scans =
            database.librarySourceQueries.all().executeAsList().mapNotNull { source ->
                if (walks == Walks.None || !stillPresent(source.id)) return@mapNotNull null
                if (!scanner.needsWalk(source.id, (walks as? Walks.Since)?.time?.toEpochMilli())) return@mapNotNull null
                scanner.scan(source.id, sourceAt(source.kind, source.root)) {
                    reads.awaitIdle()
                    clock.instant() < deadline
                }
            }

        val budget = budget(settingsStore.current().dailyBudgetBytes)
        // Time zones and place names share one table, loaded only if a file needs it.
        val places = lazy(::loadPlaces)
        val zoneAt = { p: GeoPoint -> places.value.zoneAt(p.latitude, p.longitude) }
        val processor =
            MetadataProcessor(
                database,
                kept,
                userData,
                zoneAt,
                clock,
                attempts,
                activity,
                ZoneId.systemDefault(),
                storage = storage,
            )
        val metadata =
            database.librarySourceQueries.all().executeAsList().map { source ->
                processor.process(source.id, sourceAt(source.kind, source.root), budget) {
                    reads.awaitIdle()
                    clock.instant() < deadline && backgroundAllowed()
                }
            }
        // Local work only: place names from kept positions, and thumbnails from
        // kept masters and embedded previews. It gets time of its own even when
        // metadata used the pass's: otherwise, during a backlog, no tile is made
        // until every file's details are read.
        val localDeadline = maxOf(deadline, clock.instant().plus(LOCAL_WORK))
        PlaceProcessor(database, loadPlaces = { places.value }).process { clock.instant() < localDeadline }
        val thumbnails =
            database.librarySourceQueries.all().executeAsList().map { source ->
                previews.deriveThumbnails(source.id) { clock.instant() < localDeadline }
            }
        enqueuePreviewsIfPending(settingsStore.current(), ExistingWorkPolicy.KEEP)
        return IndexResult(scans, metadata, thumbnails)
    }

    /**
     * Runs [pass] unless the phone's storage is below its floor, and records whether
     * it paused for storage ([storagePause]): before it starts, as its result says, or
     * because a write outside the processors (listing, place names) found the disk
     * full. [paused] makes the result of a pass that did not run.
     */
    private suspend fun <R : PassResult> pausingForStorage(paused: (StorageFull) -> R, pass: suspend () -> R): R {
        val result =
            storage.check()?.let(paused)
                ?: try {
                    pass()
                } catch (e: Exception) {
                    paused(LocalStorage.fullIn(e) ?: throw e)
                }
        storagePause.value = result.storageFull
        return result
    }

    /** A folder may be removed while a pass runs; [removeFolder] does not wait for it. */
    private fun stillPresent(sourceId: Long) = database.librarySourceQueries.byId(sourceId).executeAsOneOrNull() != null

    /** The folder's display name, or its document ID when the provider cannot say (offline, revoked). */
    private fun displayNameOf(treeUri: Uri): String {
        val documentId = DocumentsContract.getTreeDocumentId(treeUri)
        val documentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)
        return try {
            resolver
                .query(documentUri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        } catch (_: IllegalStateException) {
            null // RSAF's rclone and network errors
        } catch (_: SecurityException) {
            null
        } ?: documentId
    }

    companion object {
        private const val SOURCE_KIND_SAF = "saf"
        private const val SOURCE_KIND_RCLONE = "rclone"
        private const val MAX_CONFIG_BYTES = 1024 * 1024
        private const val VISIBLE_DELAY_MILLIS = 500L
        private const val VISIBLE_LINGER_MILLIS = 3_000L

        /**
         * Time local work (places, thumbnails) gets after metadata in every pass: about
         * a thousand thumbnails, and it keeps a job pass inside its ten minutes.
         */
        private val LOCAL_WORK = Duration.ofMinutes(1)

        /** A pass while the app is open: short, so leaving the screen loses little. */
        private val OPEN_PASS = Duration.ofMinutes(2)

        /** How long the open app waits before looking for work again. */
        private const val OPEN_IDLE = 60_000L

        /** Download estimate per file's metadata: measured about 130 KB on the fixtures. */
        private const val TYPICAL_HEADER_BYTES = 150_000L

        /** Storage estimate per master before any is kept; measured about 90 KB on the fixtures. */
        private const val TYPICAL_MASTER_BYTES = 100_000.0

        /** A 543 MB fixture video read under 1 MB for its frame. */
        private const val TYPICAL_VIDEO_FRAME_BYTES = 2_000_000L

        /**
         * Creates the engine. Call once per process, from the app's [EngineHost], and
         * off the main thread: it opens and may migrate the databases.
         */
        fun create(context: Context): LightViewEngine {
            val app = context.applicationContext
            val databases = EngineDatabases.open(app)
            return LightViewEngine(
                context = app,
                database = databases.catalog,
                kept = databases.kept,
                user = databases.user,
                settingsStore = SettingsStore(app),
                workManager = WorkManager.getInstance(app),
            )
        }
    }
}

/** Persisted URI permissions; separated so tests can use trees without a picker grant. */
internal interface UriGrants {
    fun persistRead(uri: Uri)

    fun release(uri: Uri)
}

/**
 * Grants through the content resolver. A tree served by this app's own provider (the
 * debug build's test fixtures) needs none: an app can always read its own provider.
 */
private class ResolverUriGrants(private val context: Context) : UriGrants {
    override fun persistRead(uri: Uri) {
        if (isOwn(uri)) return
        context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    override fun release(uri: Uri) {
        if (isOwn(uri)) return
        // Releasing a grant that is already gone is harmless.
        runCatching {
            context.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun isOwn(uri: Uri): Boolean {
        val authority = uri.authority ?: return false
        return context.packageManager.resolveContentProvider(authority, 0)?.packageName == context.packageName
    }
}

/**
 * What a background pass leaves: more work for a follow-up, a source failure to retry
 * after, or a pause for local storage, which the next scheduled pass checks again.
 */
interface PassResult {
    val moreWork: Boolean
    val sourceFailed: Boolean

    /** Set when the pass paused because the phone's storage is low or full; never more work then. */
    val storageFull: StorageFull?
}

/** Outcome of one [LightViewEngine.indexAll] pass, per library folder. */
data class IndexResult(
    val scans: List<ScanReport>,
    val metadata: List<ProcessReport>,
    val thumbnails: List<ThumbnailReport>,
    /** Set when the pass paused for storage before it began, or a write outside the processors found the disk full. */
    private val paused: StorageFull? = null,
) : PassResult {
    override val storageFull: StorageFull?
        get() =
            paused
                ?: metadata.firstNotNullOfOrNull { (it.stop as? StopReason.LocalResource)?.cause }
                ?: thumbnails.firstNotNullOfOrNull { it.storageFull }

    override val moreWork: Boolean
        get() =
            storageFull == null &&
                (
                    scans.any { it.status == ScanStatus.Running && it.cause == null } ||
                        metadata.any { it.stop == StopReason.TimeUp } ||
                        thumbnails.any { !it.finished }
                )

    /** A folder could not be listed or read for a reason that may pass; see [mayPassOnItsOwn]. */
    override val sourceFailed: Boolean
        get() =
            scans.any { it.status == ScanStatus.Running && it.cause?.mayPassOnItsOwn == true } ||
                metadata.any { it.stop.isPassingSourceFailure }
}

/** Outcome of one [LightViewEngine.fetchMasters] pass, per library folder. */
data class PreviewPassResult(val reports: List<MasterReport>) : PassResult {
    override val storageFull: StorageFull?
        get() = reports.firstNotNullOfOrNull { (it.stop as? StopReason.LocalResource)?.cause }

    override val moreWork: Boolean get() = storageFull == null && reports.any { it.stop == StopReason.TimeUp }

    /** A folder's originals could not be read for a reason that may pass; see [mayPassOnItsOwn]. */
    override val sourceFailed: Boolean get() = reports.any { it.stop.isPassingSourceFailure }
}

/**
 * Whether a later attempt may succeed without the user: a dropped connection or a
 * server error may, while lost access or an expired sign-in waits for them (and is
 * shown as such), so retrying it would only spend battery.
 */
private val SourceError.mayPassOnItsOwn: Boolean
    get() = this != SourceError.PermissionRevoked && this != SourceError.AuthExpired

private val StopReason.isPassingSourceFailure: Boolean
    get() = this is StopReason.SourceUnavailable && error.mayPassOnItsOwn

/** What [LightViewEngine.storage] measured, in bytes. */
data class StorageUse(
    /** Kept master previews: downloaded once, so they are never deleted to save space. */
    val previewBytes: Long,
    /** Grid thumbnails, made on the phone from previews and embedded images. */
    val thumbnailBytes: Long,
    /** Photo details downloaded from the cloud (header blocks, tag dumps): kept, they cost bandwidth. */
    val detailBytes: Long,
    /** The catalog: the index of files and their details, rebuilt locally with no downloads. */
    val catalogBytes: Long,
    /** Everything else: the user's albums and choices, settings. */
    val otherBytes: Long,
    /** Originals viewed or zoomed into; clearing them costs only downloading again. */
    val originalCacheBytes: Long,
)

/** What fetching master previews for one [scope] would take; see [LightViewEngine.previewEstimates]. */
data class PreviewEstimate(val scope: PreviewScope, val items: Long, val downloadBytes: Long, val storageBytes: Long)

/** Which folders an index pass walks before reading metadata. */
sealed interface Walks {
    /**
     * Every folder not walked completely since [time]: the user asked to index then. A
     * restarted request keeps its time, so what it walked stays walked.
     */
    data class Since(val time: Instant) : Walks

    /** Folders whose last walk is old enough to repeat, and walks in progress: a scheduled pass. */
    data object Due : Walks

    /** None: only read metadata for files already listed. */
    data object None : Walks
}

/** Outcome of [LightViewEngine.addFolder]. */
sealed interface AddFolderResult {
    data class Added(val sourceId: Long) : AddFolderResult

    /** The folder was already in the library; nothing changed. */
    data class AlreadyAdded(val sourceId: Long) : AddFolderResult

    /** The picker's URI carried no persistable read grant. */
    data object GrantRejected : AddFolderResult

    /** The rclone remote is not a usable remote of the imported config, or none is imported. */
    data object RemoteUnusable : AddFolderResult

    /** The rclone folder could not be listed: it does not exist, or the remote is unreachable. */
    data class FolderUnreadable(val error: SourceError) : AddFolderResult
}

/** Outcome of [LightViewEngine.importRcloneConfig]. */
sealed interface RcloneImportResult {
    /**
     * Kept; [remotes] are the usable crypt remotes to add folders from, and [clients]
     * say which Google client each Drive remote uses ([RcloneConfigCheck.driveClients]).
     */
    data class Imported(val remotes: List<String>, val clients: List<String>) : RcloneImportResult

    /** Not usable; [reason] says why and what to do. */
    data class Invalid(val reason: String) : RcloneImportResult

    data class Unreadable(val reason: String) : RcloneImportResult
}

/** Outcome of [LightViewEngine.removeFolder]. */
sealed interface RemoveFolderResult {
    data object Removed : RemoveFolderResult

    data object NotFound : RemoveFolderResult
}
