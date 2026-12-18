// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.StatFs
import android.os.storage.StorageManager
import android.provider.Settings
import android.util.Log
import `in`.onpy.lightview.engine.android.auth.google.DriveAccess
import `in`.onpy.lightview.engine.android.auth.google.DriveAuth
import `in`.onpy.lightview.engine.android.auth.google.FakeDriveAccess
import `in`.onpy.lightview.engine.android.auth.google.SignInResult
import `in`.onpy.lightview.engine.android.auth.google.SignedOut
import `in`.onpy.lightview.engine.android.backup.Backups
import `in`.onpy.lightview.engine.android.diagnostics.Reliability
import `in`.onpy.lightview.engine.android.diagnostics.diagnosticsReport
import `in`.onpy.lightview.engine.android.media.AndroidPreviewCodec
import `in`.onpy.lightview.engine.android.media.Originals
import `in`.onpy.lightview.engine.android.media.OwnerDownloads
import `in`.onpy.lightview.engine.android.media.OwnerReads
import `in`.onpy.lightview.engine.android.media.PlayableOriginal
import `in`.onpy.lightview.engine.android.media.Playback
import `in`.onpy.lightview.engine.android.media.SourceDescriptors
import `in`.onpy.lightview.engine.android.media.VideoFrames
import `in`.onpy.lightview.engine.android.notices.AccessAlerts
import `in`.onpy.lightview.engine.android.notices.Milestones
import `in`.onpy.lightview.engine.android.notices.SyncNotifications
import `in`.onpy.lightview.engine.android.phone.AndroidPhoneLoad
import `in`.onpy.lightview.engine.android.phone.PhoneAccess
import `in`.onpy.lightview.engine.android.phone.PhoneMediaStore
import `in`.onpy.lightview.engine.android.phone.PhoneWatch
import `in`.onpy.lightview.engine.android.phone.capable
import `in`.onpy.lightview.engine.android.platform.EngineDatabases
import `in`.onpy.lightview.engine.android.platform.EngineLog
import `in`.onpy.lightview.engine.android.platform.KeystoreSecretStore
import `in`.onpy.lightview.engine.android.platform.KeystoreUnlockedSecretStore
import `in`.onpy.lightview.engine.android.platform.PhoneSignals
import `in`.onpy.lightview.engine.android.platform.SettingsStore
import `in`.onpy.lightview.engine.android.platform.bundledPlaces
import `in`.onpy.lightview.engine.android.smart.AndroidPixels
import `in`.onpy.lightview.engine.android.smart.SmartFeaturesOnPhone
import `in`.onpy.lightview.engine.android.status.StatusFeed
import `in`.onpy.lightview.engine.android.work.NowActions
import `in`.onpy.lightview.engine.android.work.PreviewEstimate
import `in`.onpy.lightview.engine.android.work.Schedule
import `in`.onpy.lightview.engine.android.work.Start
import `in`.onpy.lightview.engine.android.work.WorkLoop
import `in`.onpy.lightview.engine.android.work.WorkNotification
import `in`.onpy.lightview.engine.backup.file.LibraryBackup
import `in`.onpy.lightview.engine.backup.keys.BackupKeys
import `in`.onpy.lightview.engine.backup.sync.LibrarySync
import `in`.onpy.lightview.engine.backup.sync.SyncStatus
import `in`.onpy.lightview.engine.backup.sync.format.DeviceInfo
import `in`.onpy.lightview.engine.backup.sync.space.DriveAppData
import `in`.onpy.lightview.engine.backup.sync.space.DriveSpace
import `in`.onpy.lightview.engine.backup.sync.state.IntentSecrets
import `in`.onpy.lightview.engine.backup.sync.state.Intents
import `in`.onpy.lightview.engine.backup.sync.state.SyncStore
import `in`.onpy.lightview.engine.browse.search.PhotoStatus
import `in`.onpy.lightview.engine.browse.search.Search
import `in`.onpy.lightview.engine.browse.search.SearchAnswer
import `in`.onpy.lightview.engine.browse.search.SearchIndex
import `in`.onpy.lightview.engine.browse.search.SearchRequest
import `in`.onpy.lightview.engine.browse.search.Suggestion
import `in`.onpy.lightview.engine.browse.timeline.FaceInItem
import `in`.onpy.lightview.engine.browse.timeline.Library
import `in`.onpy.lightview.engine.browse.timeline.TimelineItem
import `in`.onpy.lightview.engine.browse.viewer.ShareFolder
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.data.choices.ItemsChange
import `in`.onpy.lightview.engine.data.choices.KIND_PHONE
import `in`.onpy.lightview.engine.data.choices.Mark
import `in`.onpy.lightview.engine.data.choices.UserData
import `in`.onpy.lightview.engine.data.db.IN_CHUNK
import `in`.onpy.lightview.engine.data.db.LocalFiles
import `in`.onpy.lightview.engine.data.db.LocalStorage
import `in`.onpy.lightview.engine.data.db.StorageFull
import `in`.onpy.lightview.engine.data.kept.KeptStore
import `in`.onpy.lightview.engine.data.kept.PreviewFiles
import `in`.onpy.lightview.engine.derived.db.DerivedDatabase
import `in`.onpy.lightview.engine.library.LibraryStages
import `in`.onpy.lightview.engine.library.folders.AddFolderResult
import `in`.onpy.lightview.engine.library.folders.Encryption
import `in`.onpy.lightview.engine.library.folders.Folders
import `in`.onpy.lightview.engine.library.folders.RemoveFolderResult
import `in`.onpy.lightview.engine.library.folders.ShowFolderResult
import `in`.onpy.lightview.engine.library.previews.PreviewProcessor
import `in`.onpy.lightview.engine.library.scan.PhoneIndex
import `in`.onpy.lightview.engine.library.scan.Scanner
import `in`.onpy.lightview.engine.library.tidy.GoneDeletion
import `in`.onpy.lightview.engine.library.tidy.Maintenance
import `in`.onpy.lightview.engine.library.tidy.RepairKind
import `in`.onpy.lightview.engine.media.places.PlaceTable
import `in`.onpy.lightview.engine.ml.litert.LiteRtRuntime
import `in`.onpy.lightview.engine.ml.onnx.OnnxRuntime
import `in`.onpy.lightview.engine.models.ModelCatalog
import `in`.onpy.lightview.engine.models.ModelJobs
import `in`.onpy.lightview.engine.models.ModelRuntime
import `in`.onpy.lightview.engine.models.PixelDecoder
import `in`.onpy.lightview.engine.smart.analysis.Device
import `in`.onpy.lightview.engine.smart.analysis.PhoneLoad
import `in`.onpy.lightview.engine.smart.derived.DerivedStore
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.PhoneSource
import `in`.onpy.lightview.engine.source.ReadPattern
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.budget.DownloadBudget
import `in`.onpy.lightview.engine.source.budget.MeteredMediaSource
import `in`.onpy.lightview.engine.source.drive.DRIVE_API
import `in`.onpy.lightview.engine.system.diagnostics.LogFile
import `in`.onpy.lightview.engine.system.health.CheckKind
import `in`.onpy.lightview.engine.system.health.Health
import `in`.onpy.lightview.engine.system.health.Issues
import `in`.onpy.lightview.engine.system.settings.EngineSettings
import `in`.onpy.lightview.engine.system.settings.PhoneStorage
import `in`.onpy.lightview.engine.system.settings.PreviewScope
import `in`.onpy.lightview.engine.system.settings.StorageUse
import `in`.onpy.lightview.engine.system.status.EngineStatus
import `in`.onpy.lightview.engine.system.status.EngineStatusFlows
import `in`.onpy.lightview.engine.system.status.FolderStatus
import `in`.onpy.lightview.engine.system.status.LibraryStatus
import `in`.onpy.lightview.engine.user.db.UserDatabase
import `in`.onpy.lightview.engine.work.Activity
import `in`.onpy.lightview.engine.work.Conditions
import `in`.onpy.lightview.engine.work.Derivations
import `in`.onpy.lightview.engine.work.Lanes
import `in`.onpy.lightview.engine.work.MobileData
import `in`.onpy.lightview.engine.work.NowAction
import `in`.onpy.lightview.engine.work.PipelineRequests
import `in`.onpy.lightview.engine.work.Power
import `in`.onpy.lightview.engine.work.Rules
import `in`.onpy.lightview.engine.work.StageId
import `in`.onpy.lightview.engine.work.Wait
import `in`.onpy.lightview.engine.work.WorkAttempts
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.time.Duration.Companion.seconds

/**
 * One instance per process, owned by the app's `Application` ([EngineHost]), as the catalog has a
 * single writer. Background work runs in [lanes], each one at a time whoever runs it; the phone's own
 * photos are indexed apart ([PhoneWatch]).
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
    derived: DerivedDatabase,
    private val settingsStore: SettingsStore,
    private val schedule: Schedule,
    private val resolver: ContentResolver = context.contentResolver,
    val drive: DriveAccess = SignedOut,
    sources: (kind: String, root: String) -> MediaSource? = { _, _ -> null },
    driveApi: String = DRIVE_API,
    // Timestamps only; calendar days follow the device's zone at the time of use.
    private val clock: Clock = Clock.systemUTC(),
    // Masters are kept, as they cost a download; thumbnails are rebuildable.
    private val files: PreviewFiles =
        LocalFiles(context.noBackupFilesDir).let { PreviewFiles(it.masters, it.thumbnails) },
    modelCatalog: ModelCatalog = ModelCatalog.RELEASE,
    modelHosts: Set<String> = ModelCatalog.HOSTS,
    modelSchemes: Set<String> = setOf("https"),
    capable: () -> Boolean = lazy { capable(context) }::value,
    private val device: Device =
        Device(
            File(context.noBackupFilesDir, "xnnpack"),
            AndroidPhoneLoad(context),
            context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode,
            Build.FINGERPRINT,
            capable,
            EngineLog,
        ),
    modelRuntime: ModelRuntime = OnnxRuntime(device) + LiteRtRuntime(device),
    pixels: PixelDecoder = AndroidPixels,
    phone: PhoneLoad = device,
    modelJobs: ModelJobs = ModelJobs(schedule::modelDownloads),
) {
    private val derivedStore = DerivedStore(derived, database, clock, EngineLog)

    private val userData = UserData(user, database, clock)

    private val phoneMedia = PhoneMediaStore(context)

    private val storagePause = MutableStateFlow<StorageFull?>(null)

    private val descriptors = SourceDescriptors(context.getSystemService(StorageManager::class.java))

    private val attempts = WorkAttempts(database, clock)

    private val storage = LocalStorage({ StatFs(context.noBackupFilesDir.path).availableBytes })

    val reliability = Reliability(context, database, clock) { signals.now.value.metered }

    val activity = Activity(clock)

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

    // A failure in one job ends that job alone, never the process, which would take the open app with it.
    private val onDemand =
        CoroutineScope(
            SupervisorJob() + Dispatchers.IO +
                CoroutineExceptionHandler { _, e -> EngineLog.error("engine job failed", e) },
        )

    private val phoneStorage = PhoneStorage(context.noBackupFilesDir, originals)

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
            phoneMedia,
            onPhone = {
                database.librarySourceQueries
                    .byId(it)
                    .executeAsOneOrNull()
                    ?.on_phone == 1L
            },
            openedOnMobile = { MobileData.Originals in live.value.onMobile },
            isMetered = { signals.now.value.metered },
        )

    // Running work checks these before each file, so a pause or a switch to mobile data stops it at once.
    private val live = MutableStateFlow(EngineSettings())

    private val settingsLock = Mutex()

    private val alerts = AccessAlerts(context, database, drive, clock)

    private val backupKeys =
        BackupKeys(
            KeystoreSecretStore(File(context.noBackupFilesDir, "backup.key.enc")),
            KeystoreUnlockedSecretStore(context, File(context.noBackupFilesDir, "backup.passphrase.enc")),
        )

    private val libraryBackup = LibraryBackup(database, kept, userData, files, clock, derivedStore::forget)

    private val requests = PipelineRequests(File(context.noBackupFilesDir, "pipeline.json"))

    private val syncStore = SyncStore(user)

    private val milestones = Milestones(context)

    val sync: LibrarySync =
        LibrarySync(
            DriveAppData(
                drive.appData,
                driveApi,
                log = EngineLog,
            ),
            userData,
            syncStore,
            device = { deviceInfo(context) },
            backupKeys,
            KeystoreSecretStore(File(context.noBackupFilesDir, "sync.key.enc")),
            clock,
            settings = { live.value },
            backup = libraryBackup,
            budget = { budget },
            previewsSince = { previewsSince(live.value) },
            requests = requests,
            intents = Intents(user, intentSecrets(context), clock),
            ask = { work.ask(it) },
            askLater = { stage, after -> work.askLater(stage, after) },
            pipeline = { lanes.status },
            dailyLimit = ::dailyLimit,
            notices = SyncNotifications(context, milestones),
            walkedInFull = { database.scanRunQueries.walkedInFull().executeAsOne() },
            log = EngineLog,
        )

    // Local work brings back what archiving cleaned up from an item unarchived.
    suspend fun setMark(assetIds: List<String>, mark: Mark, on: Boolean): ItemsChange =
        withContext(Dispatchers.IO) { userData.setMark(assetIds, mark, on) }.also {
            sync.requestSoon()
            if (it.unarchived) work.ask(StageId.Derive)
        }

    val smartFeatures: SmartFeaturesOnPhone =
        SmartFeaturesOnPhone(
            context,
            database,
            derivedStore,
            userData.people,
            userData.peopleChanges,
            files,
            modelCatalog,
            modelHosts,
            modelSchemes,
            modelRuntime,
            pixels,
            { locator, longSide -> phoneMedia.upright(locator.toLong(), longSide) },
            phone,
            capable,
            attempts,
            activity,
            clock,
            settings = { live.value },
            updateSettings = ::updateSettings,
            askAnalysis = { work.ask(StageId.Analysis) },
            peopleChanged = sync::requestSoon,
            inFront = { work.inFront },
            online = { signals.now.map { it.online } },
            modelJobs,
            scope = onDemand,
        )

    val backups =
        Backups(
            libraryBackup,
            backupKeys,
            resolver,
            clock,
            appVersion(context),
            milestones,
            sync::keyChanged,
            sync::keyShown,
        )

    private val starting = Mutex()

    // Until set, every start tries again, so one failure is not kept for the process.
    @Volatile private var started = false

    /**
     * The constructor does no I/O; this loads the saved settings, as work must never follow the
     * defaults. The next call tries again after a failure.
     */
    suspend fun start() {
        if (started) return
        starting.withLock {
            if (started) return
            startNow()
            started = true
        }
    }

    // Safe to run again after it threw: every step is idempotent.
    private suspend fun startNow() {
        live.value = settingsStore.current()
        withContext(Dispatchers.IO) {
            sync.start()
            recover()
        }
        onDemand.launch { settingsStore.settings.collect { live.value = it } }
    }

    // Anything open when a process dies is closed here, before any work runs.
    private suspend fun recover() {
        // A rebuild or a restore leaves the catalog's copy of the user's choices behind.
        userData.syncMirror()
        // Older builds kept every sync intent's secret in this one file.
        File(context.noBackupFilesDir, "sync.intents.enc").delete()
        // Checks for crypt folders kept before the library held them, for other devices' configs.
        onDemand.launch { folders.recordCryptChecks() }
        attempts.closeInterrupted()
        // The previous process's work notification is ongoing, so the user cannot swipe it.
        WorkNotification.clearLeftOver(context)
        // So status counts are right before any run.
        Derivations().record(database)
        val exit = reliability.recordExits()
        smartFeatures.recover(exit.stoppedByUser)
        onDemand.launch { device.lastExit(exit.device) }
        onDemand.launch { alerts.check() }
        // The schedule follows the settings even if a process died between a change and
        // its effects: periodic runs with the current rules, and a timed pause's resume.
        onDemand.launch {
            val settings = live.value
            schedule.followSettings(settings.onMobile)
            val until = settings.pausedUntil ?: return@launch
            // A timed pause whose resume job did not run (the app was closed, Doze) ends now.
            if (until.isAfter(clock.instant())) {
                schedule.resumeAfter(Duration.between(clock.instant(), until))
            } else {
                updateSettings { it.copy(downloadsPaused = false, pausedUntil = null) }
            }
        }
    }

    private fun previewsSince(settings: EngineSettings) =
        settings.previewScope.since(LocalDateTime.now(clock.withZone(ZoneId.systemDefault())))

    private val searchIndex = SearchIndex(database, smartFeatures.people.moves)

    val library: Library = Library(database, files, smartFeatures.people.moves, searchIndex)

    private val places = PlaceTable { context.bundledPlaces() }

    private val finder = Search(searchIndex, smartFeatures.search, clock, loadPlaces = places)

    /**
     * Words fill clauses with the names they read, and the rest match names and, once Photo search
     * is ready, what is in a photo. A result's items are read with [Library.itemsOf].
     */
    suspend fun search(request: SearchRequest): SearchAnswer {
        val started = System.nanoTime()
        val answer = finder.search(request)
        // Logcat only, and counts only, so slow searches show without filling the log file.
        val cost = answer.cost
        val scored = if (answer.status is PhotoStatus.Ready) "scored" else "not asked or unavailable"
        val steps =
            listOf(
                "vocabulary" to cost.vocabulary,
                "reading" to cost.reading,
                "docs" to cost.docs,
                "scan" to cost.scan,
                "vector read" to cost.vectors,
                "text encode" to cost.encode,
                "scoring" to cost.scoring,
            )
        Log.i(
            TAG,
            "search ${(System.nanoTime() - started) / 1_000_000} ms: ${cost.scanned} scanned, " +
                "${answer.items.size} found, photo search $scored; " +
                steps.joinToString { (step, time) -> "$step ${time.inWholeMilliseconds} ms" },
        )
        return answer
    }

    /** Names the words being typed may be heading for; no model, so at every key. */
    suspend fun suggest(text: String): List<Suggestion> = finder.suggest(text)

    /** The app is out of sight: what searches keep is given back. */
    fun uiHidden() {
        smartFeatures.uiHidden()
        finder.release()
    }

    /** The app is in the background: caches are given back too. */
    fun trimMemory() {
        smartFeatures.trimMemory()
        finder.release()
    }

    /** Call when Search opens, so the first query doesn't wait for the text tower to load. */
    fun prepareSearch() {
        onDemand.launch { finder.prepare() }
    }

    suspend fun facesShown(itemId: String): List<FaceInItem>? =
        if (smartFeatures.peopleOn) library.facesIn(itemId).filterNot { it.personHidden } else null

    val issues =
        Issues(database, kept, userData, files, attempts.maxAttempts, previews::retryMasters) {
            withContext(Dispatchers.IO) { workAgain() }
        }

    val maintenance =
        Maintenance(
            database,
            kept,
            files,
            Derivations(),
            previews::again,
            clock,
            userData::hidesFolders,
            derivedStore::forget,
            userData::archivedBefore,
            userData::unignore,
        )

    suspend fun repair(assetIds: Set<String>, kinds: Set<RepairKind>): Int {
        val touched = maintenance.run(assetIds, kinds)
        if (touched > 0) withContext(Dispatchers.IO) { workAgain() }
        return touched
    }

    private fun workAgain() {
        work.ask(StageId.Details)
        work.ask(StageId.Derive)
        work.ask(StageId.Previews)
        work.ask(StageId.Analysis)
    }

    /** Never deletes anything in Drive, nor the user's choices. */
    suspend fun deleteGone(ids: Set<Long>): GoneDeletion = maintenance.deleteGone(ids)

    suspend fun ignoreCheck(kind: CheckKind, ignored: Boolean) {
        updateSettings { it.copy(ignoredHealth = if (ignored) it.ignoredHealth + kind else it.ignoredHealth - kind) }
    }

    suspend fun libraryFolders(): List<FolderStatus> = withContext(Dispatchers.IO) { statusFeed.folders() }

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

    val folders =
        Folders(
            database,
            userData,
            sync::requestSoon,
            KeystoreSecretStore(File(context.noBackupFilesDir, "crypt.conf.enc")),
            drive,
            { kind, root -> sources(kind, root) ?: PhoneSource(phoneMedia).takeIf { kind == KIND_PHONE } },
            driveApi,
        )

    /** After the phone's media or the app's access to it changed. */
    fun phoneChanged() {
        phoneWatch.changed()
    }

    /** Removing the phone's own photos also ends their watch. */
    suspend fun removeFolder(sourceId: Long, fromLibrary: Boolean): RemoveFolderResult =
        withContext(Dispatchers.IO) { folders.remove(sourceId, fromLibrary) }.also { phoneChanged() }

    fun phoneAccess(): PhoneAccess = phoneMedia.access()

    /** The tile of a phone item, in Android's trash too, as JPEG; null for anything else or when there is none. */
    suspend fun phoneThumbnail(assetId: String, side: Int): ByteArray? =
        withContext(Dispatchers.IO) {
            val file = database.sourceObjectQueries.phoneTileOf(assetId).executeAsOneOrNull()
            file?.let {
                phoneMedia.thumbnail(
                    it.locator.toLong(),
                    side,
                    it.orientation?.toInt(),
                    frontCamera = it.lens?.contains("front", ignoreCase = true) == true,
                )
            }
        }

    /**
     * Moves the phone's own among [assetIds] to Android's trash, or back, once the user says yes to Android's
     * dialog ([confirm]); the others are left alone. The catalog follows at once.
     *
     * @return how many moved; 0 when the user said no.
     */
    suspend fun trash(assetIds: List<String>, trashed: Boolean, confirm: suspend (IntentSender) -> Boolean): Int {
        val files =
            withContext(Dispatchers.IO) {
                assetIds.chunked(IN_CHUNK).flatMap { database.sourceObjectQueries.phoneFilesOf(it).executeAsList() }
            }
        if (files.isEmpty() ||
            !confirm(phoneMedia.trashRequest(files.map { it.locator.toLong() to it.kind }, trashed))
        ) {
            return 0
        }
        withContext(Dispatchers.IO) { Scanner(database, clock).trashed(files.map { it.id }, trashed) }
        return files.size
    }

    /** The phone's items in Android's trash, newest first; empty when access is gone. */
    suspend fun trashed(): List<TimelineItem> =
        withContext(Dispatchers.IO) {
            val ids =
                try {
                    phoneMedia.trashedIds()
                } catch (_: SourceException) {
                    emptyList()
                }
            library.trashed(ids.map(Long::toString))
        }

    /** Lists what Android lets the app read, at once and again whenever it changes. */
    suspend fun addPhone(): AddFolderResult = withContext(Dispatchers.IO) { folders.addPhone().also { phoneChanged() } }

    private val stages =
        LibraryStages(
            database,
            kept,
            userData,
            ::sourceOf,
            previews,
            maintenance,
            libraryBackup,
            { budget },
            reads::awaitIdle,
            attempts,
            activity,
            storage,
            clock,
            requests,
            appRun = { lanes.appRun(StageId.Walk.lane) },
            places = places,
            previewsSince = { previewsSince(live.value) },
            dailyLimit = ::dailyLimit,
            covered = sync::covered,
            freshen = sync::freshen,
            storagePaused = { storagePause.value = it },
            alert = { alerts.check() },
        )

    private val pipelineStages =
        listOf(
            sync.keysStage,
            sync.choices,
            stages.walk,
            sync.fetchDetails,
            sync.fetchPreviews,
            stages.details,
            stages.derive,
            stages.previews,
            sync.upload,
            sync.copy,
            smartFeatures.stage,
            stages.tidy,
        )

    val lanes: Lanes =
        Lanes(
            pipelineStages,
            rules = { rules(live.value) },
            conditions = ::conditions,
            clock = clock,
            scope = onDemand,
            failed = { stage, e -> EngineLog.error("stage $stage failed", e) },
            intents = sync::intentStates,
            looked = { lane, stages, at -> nowActions.endGrant(lane, stages, at) },
        )

    private val phoneIndex =
        PhoneIndex(
            database,
            { PhoneSource(phoneMedia) },
            stages::phoneDetails,
            clock,
            activity,
            // Places and search words in the open app's run; analysis in its own job, app open or not.
            changed = {
                stages.catalogChanged()
                lanes.request(StageId.Derive)
                work.wakeUp()
                // Its job runs every lane, so only when there is something to analyse.
                onDemand.launch { if (smartFeatures.stage.pending() != null) work.ask(StageId.Analysis) }
            },
            storageFull = { storagePause.value = it },
        )

    internal val phoneWatch =
        PhoneWatch(
            context,
            phoneIndex,
            started = ::start,
            hasPhone = folders::hasPhone,
            ownerIdle = reads::awaitIdle,
            updated = { alerts.check() },
            scope = onDemand,
        )

    private val statusFeed =
        StatusFeed(
            database,
            kept,
            settingsStore,
            schedule::nextPeriodicRun,
            lanes.status,
            phoneIndex.indexing,
            ::previewsSince,
            storagePause.map { it != null },
        )

    internal val playback =
        Playback(descriptors, activity, locate = { assetId ->
            database.previewQueries.contentOf(assetId).executeAsOneOrNull()?.let { content ->
                PlayableOriginal(content.name, content.size, content.motion_video_length) {
                    ownerSource(content.source_id).open(content.locator, ReadPattern.Sequential)
                }
            }
        })

    // Call on IO.
    private fun rules(settings: EngineSettings): Rules = Rules.of(settings, requests.get(), clock.instant())

    private val signals by lazy { PhoneSignals(context) }

    private fun conditions(): Conditions {
        val low = storage.check()
        storagePause.value = low
        val phone = signals.now.value
        return Conditions(
            signedIn = drive.account.value != null || !folders.hasDriveFolders(),
            online = phone.online,
            metered = phone.metered,
            power =
                when {
                    phone.onCharger -> Power.Charging
                    phone.batteryLow || phone.batterySaver -> Power.Low
                    else -> Power.Battery
                },
            storageLow = low != null,
            saver = phone.batterySaver && !phone.onCharger,
            budgetLeft = budget.roomToday(),
            budgetResetsAt = dailyLimit().resetsAt,
        )
    }

    internal val work =
        WorkLoop(
            context,
            lanes,
            schedule,
            rules = { rules(live.value) },
            network = { signals.now.map { it.network } },
            clock,
            start = ::start,
            opened = {
                // Access may have changed in Settings meanwhile.
                phoneChanged()
                sync.opened()
                smartFeatures.downloads.resume()
            },
            scope = onDemand,
        )

    private val nowActions =
        NowActions(
            database,
            lanes,
            pipelineStages,
            requests,
            sync,
            folders,
            drive,
            schedule,
            work,
            phone = { signals.now.value },
            rules = ::rules,
            settings = { live.value },
            resume = ::resumed,
            budget = { budget },
            dailyLimit = ::dailyLimit,
            previewsSince = ::previewsSince,
            previewEstimates = ::previewEstimates,
            clock = clock,
        )

    private fun dailyLimit(): Wait.DailyLimit {
        val zone = ZoneId.systemDefault()
        return Wait.DailyLimit(
            LocalDate
                .now(clock.withZone(zone))
                .plusDays(1)
                .atStartOfDay(zone)
                .toInstant(),
        )
    }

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
        if (hasDriveFolders) nowActions.walkNow()
        return result
    }

    suspend fun addDriveFolder(folderId: String, name: String, encryption: Encryption): AddFolderResult =
        withContext(Dispatchers.IO) { folders.addDrive(folderId, name, encryption) }
            .also { if (it is AddFolderResult.Added) nowActions.walkNow() }

    suspend fun reconnectFolder(sourceId: Long, folderId: String, encryption: Encryption): AddFolderResult =
        withContext(Dispatchers.IO) { folders.reconnect(sourceId, folderId, encryption) }
            .also { if (it is AddFolderResult.Added) nowActions.walkNow() }

    internal suspend fun addFolder(kind: String, root: String, name: String): AddFolderResult =
        withContext(Dispatchers.IO) { folders.add(kind, root, name) }
            .also { if (it is AddFolderResult.Added) nowActions.walkNow() }

    /** Hidden files are never deleted and keep their user data. */
    suspend fun resolveHeldSweep(sourceId: Long, hide: Boolean): Long =
        withContext(Dispatchers.IO) { Scanner(database, clock).resolveHeldSweep(sourceId, hide) }

    suspend fun showFolder(key: String): ShowFolderResult =
        withContext(Dispatchers.IO) { folders.show(key) }
            .also { if (it is ShowFolderResult.Shown) nowActions.walkNow() }

    suspend fun driveSpace(): DriveSpace? = sync.driveSpace()

    /** Call from the visible app: Android schedules a user-initiated job only then. */
    suspend fun indexNow(onMobileData: Boolean = false): Start = nowActions.indexNow(onMobileData)

    suspend fun readDetailsNow(onMobileData: Boolean = false): Start = nowActions.readDetailsNow(onMobileData)

    suspend fun downloadPreviewsNow(onMobileData: Boolean = false): Start = nowActions.downloadPreviewsNow(onMobileData)

    suspend fun syncNow(onMobileData: Boolean = false): SyncStatus = nowActions.syncNow(onMobileData)

    suspend fun mobileConsentNeeded(action: NowAction): Set<MobileData> = nowActions.mobileConsentNeeded(action)

    // Asking for work is asking for downloads, so it also ends a pause.
    private suspend fun resumed() = updateSettings { it.copy(downloadsPaused = false, pausedUntil = null) }

    suspend fun settings(): EngineSettings = settingsStore.current()

    /** Every settings writer goes through here, so no change skips its effects on the work. */
    suspend fun updateSettings(change: (EngineSettings) -> EngineSettings): EngineSettings =
        settingsLock.withLock {
            val before = settingsStore.current()
            val after = settingsStore.update(change)
            live.value = after
            withContext(Dispatchers.IO) { applySettingsChange(before, after) }
            after
        }

    // A pause needs nothing: running slices stop before their next file, as the gate asks. A timed
    // pause's resume is cancelled last, as it may be the caller.
    private fun applySettingsChange(before: EngineSettings, after: EngineSettings) {
        val rulesChanged =
            after.onMobile != before.onMobile ||
                after.mastersWhileChargingOnly != before.mastersWhileChargingOnly ||
                after.backupsWhileChargingOnly != before.backupsWhileChargingOnly
        if (rulesChanged) schedule.followSettings(after.onMobile)
        if (after.analysisWhileChargingOnly != before.analysisWhileChargingOnly) {
            schedule.analysisChargingChanged(after.analysisWhileChargingOnly)
        }
        val moreWork =
            before.downloadsPaused ||
                rulesChanged ||
                after.analysisWhileChargingOnly != before.analysisWhileChargingOnly ||
                after.previewScope != before.previewScope ||
                after.syncBackup > before.syncBackup
        if (!after.downloadsPaused && moreWork) {
            work.wakeUp()
            if (!work.inFront) schedule.runNow()
        }
        if (after.pausedUntil != before.pausedUntil) {
            after.pausedUntil?.let { schedule.resumeAfter(Duration.between(clock.instant(), it)) }
                ?: schedule.cancelResume()
        }
    }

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

    suspend fun storage(): StorageUse = phoneStorage.use()

    suspend fun clearOriginalCache(): Long = phoneStorage.clearOriginalCache()

    // A file, not text: the log is too long for a share's text.
    suspend fun diagnostics(preface: String): File {
        val settings = settingsStore.current()
        val report =
            diagnosticsReport(
                context,
                database,
                reliability,
                health,
                settings,
                storage(),
                previewsSince(settings),
                syncStore,
                clock.instant(),
            )
        return withContext(Dispatchers.IO) {
            ShareFolder(File(context.cacheDir, "shared")).start().write("light-view-diagnostics.txt") { out ->
                out.writer().use {
                    it
                        .append(if (preface.isEmpty()) "" else "$preface\n")
                        .append(report)
                        .append("\nEngine log, oldest first\n")
                        .append(EngineLog.text())
                }
            }
        }
    }

    // Counted, never limited; background reads reserve their bytes instead.
    private fun ownerSource(sourceId: Long): MediaSource = MeteredMediaSource(sourceOf(sourceId), budget)

    private fun sourceOf(sourceId: Long): MediaSource = folders.sourceOf(sourceId)

    // Days follow the device's zone at the time of use.
    private val budget by lazy {
        DownloadBudget(database, { live.value.dailyLimit.bytes }, clock, zone = { ZoneId.systemDefault() })
    }

    fun status(): Flow<EngineStatus> = statusFlows.status

    fun settingsChanges(): Flow<EngineSettings> = settingsStore.settings.distinctUntilChanged()

    fun libraryStatus(): Flow<LibraryStatus> = statusFlows.libraryStatus()

    private val statusFlows by lazy {
        EngineStatusFlows(
            statusFeed.flow(),
            library,
            drive.account,
            health,
            signals.now.map { it.network },
            onDemand,
            clock,
        )
    }

    companion object {
        /** Measured about 90 KB per master on the fixtures. */
        private const val TYPICAL_MASTER_BYTES = 100_000.0

        /** A 543 MB fixture video read under 1 MB for its frame. */
        private const val TYPICAL_VIDEO_FRAME_BYTES = 2_000_000L

        /** Call once per process, off the main thread: it opens and may migrate the databases. */
        fun create(context: Context): LightViewEngine {
            val app = context.applicationContext
            EngineLog.keepIn(LogFile(File(app.filesDir, "logs")))
            val databases = EngineDatabases.open(app)
            val fake = fakeDrive(app)
            return LightViewEngine(
                context = app,
                database = databases.catalog,
                kept = databases.kept,
                user = databases.user,
                derived = databases.derived,
                settingsStore = SettingsStore(app),
                schedule = Schedule(app),
                drive = if (fake != null) FakeDriveAccess else DriveAuth(app),
                driveApi = fake ?: DRIVE_API,
            ).apply {
                work.followTheApp()
                phoneWatch.start()
            }
        }

        // Never in a release build.
        private fun fakeDrive(context: Context): String? {
            if (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return null
            return File(context.noBackupFilesDir, "fake-drive").takeIf { it.isFile }?.readText()?.trim()
        }
    }
}

/**
 * How long the process's own work waits after it starts: run at once, it took the CPU and the
 * catalog from the app's first screen and made its queries several times slower.
 */
internal val START_GRACE = 3.seconds

private fun appVersion(context: Context): String =
    context.packageManager
        .getPackageInfo(context.packageName, 0)
        .versionName
        .orEmpty()

private fun deviceInfo(context: Context): DeviceInfo {
    val model = Build.MODEL.orEmpty()
    val name = Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
    return DeviceInfo(name?.takeIf { it.isNotBlank() } ?: model, model, appVersion(context))
}

// One file per intent under the Keystore, so one that can't be read never costs another.
private fun intentSecrets(context: Context): IntentSecrets {
    val dir = File(context.noBackupFilesDir, "sync.intents")

    fun store(name: String) = KeystoreSecretStore(File(dir, "$name$SECRET"))
    return object : IntentSecrets {
        override fun load(name: String) = store(name).load()

        override fun save(name: String, text: String) {
            dir.mkdirs()
            store(name).save(text)
        }

        override fun delete(name: String) = store(name).delete()

        override fun names(): Set<String> =
            dir
                .listFiles()
                .orEmpty()
                .map { it.name }
                .filter { it.endsWith(SECRET) }
                .map { it.removeSuffix(SECRET) }
                .toSet()
    }
}

private const val SECRET = ".enc"

internal const val TAG = "LightView"
