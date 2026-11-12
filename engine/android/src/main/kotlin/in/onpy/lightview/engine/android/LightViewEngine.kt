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
import `in`.onpy.lightview.engine.android.work.CopyWork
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
import `in`.onpy.lightview.engine.metadata.GeoPoint
import `in`.onpy.lightview.engine.metadata.MetadataProcessor
import `in`.onpy.lightview.engine.metadata.StopReason
import `in`.onpy.lightview.engine.pipeline.GoneDeletion
import `in`.onpy.lightview.engine.pipeline.Maintenance
import `in`.onpy.lightview.engine.pipeline.RepairKind
import `in`.onpy.lightview.engine.pipeline.RepairTarget
import `in`.onpy.lightview.engine.places.PlaceProcessor
import `in`.onpy.lightview.engine.preview.MasterReport
import `in`.onpy.lightview.engine.preview.PreviewFiles
import `in`.onpy.lightview.engine.preview.PreviewProcessor
import `in`.onpy.lightview.engine.preview.Previews
import `in`.onpy.lightview.engine.scan.Scanner
import `in`.onpy.lightview.engine.source.DRIVE_API
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.ReadPattern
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
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
 * The library engine as seen by the app: folders, indexing, status and [library].
 *
 * One instance per process, created with [create] and owned by the app's
 * `Application` ([EngineHost]); the catalog has a single writer, and index passes are
 * serialised so the daily job and "Index now" never scan a folder twice at once.
 *
 * @example
 *   val engine = LightViewEngine.create(context) // off the main thread: opens databases
 *   engine.addDriveFolder(folderId, name, Encryption.RcloneCrypt)        // listed once, then indexed
 *   engine.status().collect { render(it) }
 */
class LightViewEngine internal constructor(
    private val context: Context,
    private val database: CatalogDatabase,
    private val kept: KeptStore,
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
    val drive: DriveAccess = SignedOut,
    sources: (kind: String, root: String) -> MediaSource? = { _, _ -> null },
    /** Drive's API root; tests point it at a fake Drive. */
    driveApi: String = DRIVE_API,
    // Timestamps only; calendar days follow the device's zone at the time of use.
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

    /** Background runs and how the process ended, and the device's facts. */
    val reliability = Reliability(context, database, clock)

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

    private val phoneStorage = PhoneStorage(context.noBackupFilesDir, originals)

    /** Downloads the user started, each followed in a notification with Stop. */
    val downloads = OwnerDownloads(context)

    val reads =
        OwnerReads(
            context,
            database,
            kept,
            files,
            previews,
            originals,
            downloads,
            ::ownerSource,
            mobileData = { live.value.mobileData },
            isMetered = ::isMeteredNetwork,
        )

    /**
     * The user's settings as the store last emitted them; running work checks them before
     * each file, so a pause or a switch to mobile data stops it at once. Only the store
     * writes them: every change goes through [updateSettings].
     */
    private val live: StateFlow<EngineSettings> =
        // Seeded with the saved settings, never the defaults: work that starts with the
        // process (a sync on open, a restarted job) would otherwise queue copies needing the
        // charger, or spend under the default limit, before the store's first value arrives.
        // One small read; the engine is built off the main thread.
        settingsStore.settings.stateIn(onDemand, SharingStarted.Eagerly, runBlocking { settingsStore.current() })

    private val settingsLock = Mutex()

    /** Notifications about what only the user can fix. */
    private val alerts = AccessAlerts(context, database, drive, clock)

    /** The user's backup key. */
    private val backupKeys =
        BackupKeys(
            SecretStore(File(context.noBackupFilesDir, "backup.key.enc")),
            UnlockedSecretStore(context, File(context.noBackupFilesDir, "backup.passphrase.enc")),
        )

    private val libraryBackup = LibraryBackup(database, kept, userData, files, clock)

    /** The user's choices kept in step with the library's other devices, through Drive's hidden folder. */
    val sync =
        LibrarySync(
            context,
            DriveAppData(drive.appData, driveApi),
            userData,
            backupKeys,
            SecretStore(File(context.noBackupFilesDir, "sync.key.enc")),
            workManager,
            clock,
            onDemand,
            settings = { live.value },
            reliability = reliability,
            backup = libraryBackup,
            budget = { budget },
            transfersAllowed = ::copiesAllowed,
        )

    /** The user's marks and albums; each change is synced soon. */
    val choices = Choices(database, userData, sync::requestSoon)

    /** Backups to a file, and restoring them by merging. */
    val backups =
        Backups(
            libraryBackup,
            backupKeys,
            resolver,
            clock,
            appVersion(context),
            OwnerTasks(context),
            sync::passphraseChanged,
        )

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
        // The stages' current versions, so status counts are right before any pass runs.
        Derivations().record(database)
        onDemand.launch { reliability.recordExits() }
        onDemand.launch { alerts.check() }
        // The schedule follows the settings even if a process died between a change and
        // its effects: periodic passes with the current rules, and a timed pause's resume.
        onDemand.launch {
            val settings = settingsStore.current()
            IndexWork.schedulePeriodic(workManager, settings, ExistingPeriodicWorkPolicy.UPDATE)
            // UPDATE, so an install upgraded from an older request gets the current period and network.
            if (sync.status.value.on) SyncWork.schedule(workManager, settings, ExistingPeriodicWorkPolicy.UPDATE)
            // A copies run interrupted with the process comes back with the rules it was queued
            // under (such as "only while charging" turned off since): queue it with today's.
            CopyWork.reschedule(workManager, settings)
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
     * Whether sync's copies of kept data may continue now: as [backgroundAllowed], and on the
     * charger while Backups only while charging is on.
     */
    private fun copiesAllowed(): Boolean =
        backgroundAllowed() && (!live.value.backupsWhileChargingOnly || context.isOnPower())

    /**
     * Whether the preview scope is still the one a pass started under ([started]); a
     * pass checks before each file, so a narrower scope stops it at once.
     */
    private fun sameScope(started: EngineSettings) = live.value.previewScope == started.previewScope

    private fun previewWindow(settings: EngineSettings): Long? =
        previewsSince(settings).takeIf { it != Long.MIN_VALUE && it != Long.MAX_VALUE }

    private fun previewsSince(settings: EngineSettings) =
        settings.previewScope.since(LocalDateTime.now(clock.withZone(ZoneId.systemDefault())))

    /** Read-only views of the catalog for browsing. */
    val library = Library(database, files)

    val issues =
        Issues(database, kept, files, attempts.maxAttempts, previews::retryMasters) {
            val settings = settingsStore.current()
            // Details and previews only: syncing files again lists no folder.
            if (!settings.downloadsPaused) withContext(Dispatchers.IO) { queueWorkAgain(settings) }
        }

    /** Repairs the user starts: what each would cost, and running it. */
    val maintenance =
        Maintenance(
            database,
            kept,
            files,
            Derivations(),
            previews::again,
            { previewWindow(settingsStore.current()) },
            clock,
        )

    /**
     * Runs the repairs [kinds] for [target], then starts work, which downloads only
     * within today's budget.
     *
     * @return files the repair touched.
     */
    suspend fun repair(target: RepairTarget, kinds: Set<RepairKind>): Int {
        val touched = maintenance.run(target, kinds)
        val settings = settingsStore.current()
        if (touched > 0 && !settings.downloadsPaused) withContext(Dispatchers.IO) { queueWorkAgain(settings) }
        return touched
    }

    /** Never deletes anything in Drive, nor the user's choices. */
    suspend fun deleteGone(ids: Set<Long>): GoneDeletion = maintenance.deleteGone(ids)

    suspend fun ignoreCheck(kind: CheckKind, ignored: Boolean) {
        updateSettings { it.copy(ignoredHealth = if (ignored) it.ignoredHealth + kind else it.ignoredHealth - kind) }
    }

    suspend fun libraryFolders(): List<FolderStatus> = withContext(Dispatchers.IO) { statusFeed.folders() }

    /** Library health: checks, held sweeps, unlisted folders and problem files. */
    val health =
        Health(
            database,
            issues,
            device = reliability::deviceFacts,
            budgetSpent = { budget.roomToday() == 0L },
            storagePaused = { storagePause.value },
            ignored = { settingsStore.current().ignoredHealth },
            clock = clock,
        )

    /** The library's folders and the source each reads through. */
    val folders =
        Folders(
            database,
            SecretStore(File(context.noBackupFilesDir, "crypt.conf.enc")),
            drive,
            sources,
            driveApi,
        )

    /** Reads the bundled place table (about 15 MB in memory); each index pass loads it at most once. */
    private fun loadPlaces() = context.bundledPlaces()

    internal val playback =
        Playback(descriptors, activity, locate = { assetId ->
            database.previewQueries.contentOf(assetId).executeAsOneOrNull()?.let { content ->
                PlayableOriginal(content.name, content.size, content.motion_video_length) {
                    ownerSource(content.source_id).open(content.locator, ReadPattern.Sequential)
                }
            }
        })

    suspend fun signIn(consent: suspend (IntentSender) -> Intent?): SignInResult {
        val hasDriveFolders = withContext(Dispatchers.IO) { folders.hasDriveFolders() }
        val expected = drive.lastAccount?.takeIf { hasDriveFolders }
        val result = drive.signIn(consent)
        if (result !is SignInResult.SignedIn) return result
        // The library's folder IDs are another account's: every file would read as gone.
        if (expected != null && result.email.isNotEmpty() && result.email != expected) {
            drive.signOut()
            return SignInResult.OtherAccount(expected)
        }
        if (hasDriveFolders) runIndexJob(TransferJobs.Kind.Index, fresh = true)
        return result
    }

    suspend fun addDriveFolder(folderId: String, name: String, encryption: Encryption): AddFolderResult =
        withContext(Dispatchers.IO) { folders.addDrive(folderId, name, encryption) }
            .also { if (it is AddFolderResult.Added) runIndexJob(TransferJobs.Kind.Index, fresh = true) }

    suspend fun reconnectFolder(sourceId: Long, folderId: String, encryption: Encryption): AddFolderResult =
        withContext(Dispatchers.IO) { folders.reconnect(sourceId, folderId, encryption) }
            .also { if (it is AddFolderResult.Added) runIndexJob(TransferJobs.Kind.Index, fresh = true) }

    internal suspend fun addFolder(kind: String, root: String, name: String): AddFolderResult =
        withContext(Dispatchers.IO) { folders.add(kind, root, name) }
            .also { if (it is AddFolderResult.Added) runIndexJob(TransferJobs.Kind.Index, fresh = true) }

    /** Hidden files are never deleted and keep their user data. */
    suspend fun resolveHeldSweep(sourceId: Long, hide: Boolean): Long =
        withContext(Dispatchers.IO) { Scanner(database, clock).resolveHeldSweep(sourceId, hide) }

    /**
     * Hides the files directly in folder [path] of library folder [sourceId] on this
     * phone, or with [skipped] false shows them again ([Scanner.skipFolder]); the folders
     * inside keep their own choice. Nothing is deleted or marked missing; files shown
     * again are read on the next pass.
     */
    suspend fun skipFolder(sourceId: Long, path: String, skipped: Boolean) =
        withContext(Dispatchers.IO) { Scanner(database, clock).skipFolder(sourceId, path, skipped) }

    /**
     * Starts indexing now, as a user-initiated job that runs until the library is
     * indexed (Android 14+; an expedited pass before). Call from the visible app.
     */
    suspend fun indexNow(): Start = startIndexJob(TransferJobs.Kind.Index, fresh = true)

    /**
     * Reads the details of files already listed, without listing folders again: for
     * files that have waited, when a fresh listing would only delay them. Call from the
     * visible app.
     */
    suspend fun readDetailsNow(): Start = startIndexJob(TransferJobs.Kind.Details, fresh = false)

    /** Signed out while the library has Drive folders: nothing can be read until the user signs in. */
    private suspend fun signedOutOfDrive(): Boolean =
        drive.account.value == null && withContext(Dispatchers.IO) { folders.hasDriveFolders() }

    private suspend fun startIndexJob(kind: TransferJobs.Kind, fresh: Boolean): Start {
        if (signedOutOfDrive()) return Start.SignedOut
        runIndexJob(kind, fresh)
        return Start.Started
    }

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
    suspend fun downloadPreviewsNow(): Start {
        if (signedOutOfDrive()) return Start.SignedOut
        val settings = resumed()
        val estimate = previewEstimates().first { it.scope == settings.previewScope }.downloadBytes
        val room = budget.roomToday()
        if (!userJobs.schedule(TransferJobs.Kind.Previews, settings, minOf(estimate, room))) {
            PreviewWork.runNow(workManager, settings)
        }
        return Start.Started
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
                fetchMasters(clock.instant().plus(TRANSFER_JOB_PASS)) { kept, _ ->
                    notification.show(previewProgress(kept))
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
     * gives. Previews follow the charging setting. It runs while the app is in front
     * ([followTheApp]) and is cancelled when it leaves; work it leaves is queued for
     * background passes.
     */
    private suspend fun workWhileOpen() {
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

    /**
     * Works while any of the app's screens is started, as Android reports it, so neither
     * the UI nor the contract starts or stops it.
     */
    private fun followTheApp() {
        onDemand.launch(Dispatchers.Main) {
            ProcessLifecycleOwner.get().lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch(Dispatchers.Default) { sync.opened(isMeteredNetwork()) }
                withContext(Dispatchers.Default) { workWhileOpen() }
            }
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
     * @throws IllegalArgumentException for values [EngineSettings] refuses (negative columns);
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
     * periodic and waiting passes and copies; a pause cancels downloads, and a resume queues index
     * and preview work again; a wider preview scope queues previews; more to back up in
     * Drive syncs soon; a timed pause schedules its resume. The resume job is cancelled last, as it may be the caller.
     */
    private fun applySettingsChange(before: EngineSettings, after: EngineSettings) {
        val constraintsChanged =
            after.mobileData != before.mobileData || after.mastersWhileChargingOnly != before.mastersWhileChargingOnly
        if (constraintsChanged) {
            IndexWork.schedulePeriodic(workManager, after, ExistingPeriodicWorkPolicy.UPDATE)
            IndexWork.updateWaiting(workManager, after)
            if (sync.status.value.on) SyncWork.schedule(workManager, after, ExistingPeriodicWorkPolicy.UPDATE)
        }
        if (after.backupsWhileChargingOnly != before.backupsWhileChargingOnly ||
            after.backgroundNeedsUnmetered != before.backgroundNeedsUnmetered
        ) {
            CopyWork.reschedule(workManager, after)
        }
        // More to back up: it starts with the next sync, soon.
        if (after.syncBackup > before.syncBackup) sync.requestSoon()
        if (after.downloadsPaused) {
            if (!before.downloadsPaused) {
                PreviewWork.cancel(workManager)
            }
        } else {
            if (before.downloadsPaused) {
                queueWorkAgain(after)
                // Choices changed during the pause go out now.
                sync.requestSoon()
            }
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
            val masterBytes = kept.masterAverage() ?: TYPICAL_MASTER_BYTES
            PreviewScope.entries.map { scope ->
                val due =
                    database.previewQueries
                        .masterEstimate(
                            previewsSince(live.value.copy(previewScope = scope)),
                        ).executeAsOne()
                val downloadBytes = due.photo_bytes + due.videos * TYPICAL_VIDEO_FRAME_BYTES
                PreviewEstimate(
                    scope = scope,
                    items = due.items,
                    downloadBytes = downloadBytes,
                    storageBytes = (due.items * masterBytes).toLong(),
                    days =
                        live.value.dailyLimit.bytes
                            ?.let { (downloadBytes + it - 1) / it },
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
        // Totals of folders already finished; the current folder reports its own as it goes.
        var kept = 0
        var bytes = 0L
        val reports =
            database.librarySourceQueries.all().executeAsList().map { source ->
                previews
                    .fetchMasters(
                        source.id,
                        sourceOf(source.id),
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

    /** Space the app takes on the phone, by what it holds; see [PhoneStorage.use]. */
    suspend fun storage(): StorageUse = phoneStorage.use()

    /** Empties the original cache, which costs only downloads again; the bytes it freed. */
    suspend fun clearOriginalCache(): Long = phoneStorage.clearOriginalCache()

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
            health,
            settings,
            storage(),
            previewsSince(settings),
            clock.instant(),
        )
    }

    // Counted, never limited; background reads reserve their bytes instead.
    private fun ownerSource(sourceId: Long): MediaSource = MeteredMediaSource(sourceOf(sourceId), budget)

    private fun sourceOf(sourceId: Long): MediaSource = folders.sourceOf(sourceId)

    // Days follow the device's zone at the time of use.
    private val budget by lazy {
        DownloadBudget(database, { live.value.dailyLimit.bytes }, clock, zone = { ZoneId.systemDefault() })
    }

    private fun isMeteredNetwork() = context.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered

    /**
     * Live status, shared by every collector: emits on catalog changes (including each
     * committed batch), settings and work state, at most once a second, always ending on
     * the latest; repeats of the same status are not emitted.
     */
    fun status(): Flow<EngineStatus> = statusFlows.status

    /** The settings now, then each change, for the app (contract v2). */
    fun settingsChanges(): Flow<EngineSettings> = settingsStore.settings.distinctUntilChanged()

    /** The library's state as the app shows it; see [EngineStatusFlows.libraryStatus]. */
    fun libraryStatus(): Flow<LibraryStatus> = statusFlows.libraryStatus()

    private val statusFlows by lazy {
        EngineStatusFlows(
            context,
            statusFeed,
            library,
            drive,
            health,
            { budget },
            ::isMeteredNetwork,
            onDemand,
            clock,
        )
    }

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
                try {
                    pausingForStorage({ IndexResult(emptyList(), emptyList(), emptyList(), paused = it) }) {
                        indexNow(deadline, walks)
                    }
                } finally {
                    // What the pass found (signed out, access lost, still unchecked) reaches the user with the app closed.
                    alerts.check()
                }
            }
        }

    private suspend fun indexNow(deadline: Instant, walks: Walks): IndexResult {
        val scanner = Scanner(database, clock, activity = activity)
        val scans =
            database.librarySourceQueries.all().executeAsList().mapNotNull { source ->
                if (walks == Walks.None || !stillPresent(source.id)) return@mapNotNull null
                if (!scanner.needsWalk(source.id, (walks as? Walks.Since)?.time?.toEpochMilli())) return@mapNotNull null
                scanner.scan(source.id, sourceOf(source.id)) {
                    reads.awaitIdle()
                    clock.instant() < deadline
                }
            }
        // Files gone long enough leave the phone; nothing while a walk is still running.
        val goneDeleted = maintenance.deleteLongGone()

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
        // Download once: while sync is on and other devices' packs wait to be merged, a
        // new device would read originals for details those packs carry. This pass leaves
        // details alone, and one already reading stops before its next file once a sync
        // finds packs (opening the app starts both at once); the run of copies that
        // merges the packs queues the next pass.
        val metadata =
            if (sync.packsWaiting()) {
                emptyList()
            } else {
                database.librarySourceQueries.all().executeAsList().map { source ->
                    processor.process(source.id, sourceOf(source.id), budget) {
                        reads.awaitIdle()
                        clock.instant() < deadline && backgroundAllowed() && !sync.packsWaiting()
                    }
                }
            }
        // Local work only: place names from kept positions, and thumbnails from
        // kept masters and embedded previews. It gets time of its own even when
        // metadata used the pass's: otherwise, during a backlog, no tile is made
        // until every file's details are read.
        val localDeadline = maxOf(deadline, clock.instant().plus(LOCAL_WORK))
        PlaceProcessor(database, loadPlaces = { places.value }).process { clock.instant() < localDeadline }
        // Restored data no listed file took, once nothing more can take it.
        libraryBackup.dropUnmatched()
        val thumbnails =
            database.librarySourceQueries.all().executeAsList().map { source ->
                previews.deriveThumbnails(source.id) { clock.instant() < localDeadline }
            }
        enqueuePreviewsIfPending(settingsStore.current(), ExistingWorkPolicy.KEEP)
        return IndexResult(scans, metadata, thumbnails, goneDeleted)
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

    companion object {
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
         * off the main thread: it opens and may migrate the databases. From then on it
         * works while the app is in front ([followTheApp]).
         */
        fun create(context: Context): LightViewEngine {
            val app = context.applicationContext
            val databases = EngineDatabases.open(app)
            val fake = fakeDrive(app)
            return LightViewEngine(
                context = app,
                database = databases.catalog,
                kept = databases.kept,
                user = databases.user,
                settingsStore = SettingsStore(app),
                workManager = WorkManager.getInstance(app),
                drive = if (fake != null) FakeDriveAccess else DriveAuth(app),
                driveApi = fake ?: DRIVE_API,
            ).apply { followTheApp() }
        }

        // Never in a release build.
        private fun fakeDrive(context: Context): String? {
            if (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return null
            return File(context.noBackupFilesDir, "fake-drive").takeIf { it.isFile }?.readText()?.trim()
        }
    }
}

/** This app's version name, as backups name it. */
private fun appVersion(context: Context): String =
    context.packageManager
        .getPackageInfo(context.packageName, 0)
        .versionName
        .orEmpty()
