// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.ApplicationInfo
import android.net.ConnectivityManager
import android.os.Build
import android.os.StatFs
import android.os.SystemClock
import android.os.storage.StorageManager
import android.provider.Settings
import android.util.Log
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.WorkManager
import `in`.onpy.lightview.engine.android.preview.AndroidPreviewCodec
import `in`.onpy.lightview.engine.android.preview.PlayableOriginal
import `in`.onpy.lightview.engine.android.preview.Playback
import `in`.onpy.lightview.engine.android.preview.SourceDescriptors
import `in`.onpy.lightview.engine.android.preview.VideoFrames
import `in`.onpy.lightview.engine.android.work.AnalysisJobs
import `in`.onpy.lightview.engine.android.work.ResumeWork
import `in`.onpy.lightview.engine.android.work.Scheduler
import `in`.onpy.lightview.engine.android.work.TransferJobs
import `in`.onpy.lightview.engine.android.work.UserJobs
import `in`.onpy.lightview.engine.android.work.WorkNotification
import `in`.onpy.lightview.engine.backup.LibraryBackup
import `in`.onpy.lightview.engine.budget.DownloadBudget
import `in`.onpy.lightview.engine.budget.MeteredMediaSource
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.derived.db.DerivedDatabase
import `in`.onpy.lightview.engine.diagnostics.DiagnosticsReport
import `in`.onpy.lightview.engine.diagnostics.LogFile
import `in`.onpy.lightview.engine.io.LocalFiles
import `in`.onpy.lightview.engine.io.LocalStorage
import `in`.onpy.lightview.engine.io.StorageFull
import `in`.onpy.lightview.engine.library.CheckKind
import `in`.onpy.lightview.engine.library.Health
import `in`.onpy.lightview.engine.library.Issues
import `in`.onpy.lightview.engine.library.Library
import `in`.onpy.lightview.engine.library.LibraryStatus
import `in`.onpy.lightview.engine.ml.Analysis
import `in`.onpy.lightview.engine.ml.Component
import `in`.onpy.lightview.engine.ml.DerivedStore
import `in`.onpy.lightview.engine.ml.ModelCatalog
import `in`.onpy.lightview.engine.ml.ModelFetcher
import `in`.onpy.lightview.engine.ml.ModelRuntime
import `in`.onpy.lightview.engine.ml.Models
import `in`.onpy.lightview.engine.ml.People
import `in`.onpy.lightview.engine.ml.PixelDecoder
import `in`.onpy.lightview.engine.ml.SmartFeatures
import `in`.onpy.lightview.engine.ml.onnx.OnnxRuntime
import `in`.onpy.lightview.engine.pipeline.Conditions
import `in`.onpy.lightview.engine.pipeline.DataKind
import `in`.onpy.lightview.engine.pipeline.GoneDeletion
import `in`.onpy.lightview.engine.pipeline.Maintenance
import `in`.onpy.lightview.engine.pipeline.MobileGrant
import `in`.onpy.lightview.engine.pipeline.NowAction
import `in`.onpy.lightview.engine.pipeline.Pipeline
import `in`.onpy.lightview.engine.pipeline.RepairKind
import `in`.onpy.lightview.engine.pipeline.RepairTarget
import `in`.onpy.lightview.engine.pipeline.Rules
import `in`.onpy.lightview.engine.pipeline.RunOutcome
import `in`.onpy.lightview.engine.pipeline.StageId
import `in`.onpy.lightview.engine.pipeline.StageState
import `in`.onpy.lightview.engine.pipeline.Wait
import `in`.onpy.lightview.engine.pipeline.nextRequest
import `in`.onpy.lightview.engine.preview.PreviewFiles
import `in`.onpy.lightview.engine.preview.PreviewProcessor
import `in`.onpy.lightview.engine.scan.Scanner
import `in`.onpy.lightview.engine.source.DRIVE_API
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.ReadPattern
import `in`.onpy.lightview.engine.store.KeptStore
import `in`.onpy.lightview.engine.sync.DeviceInfo
import `in`.onpy.lightview.engine.sync.DriveAppData
import `in`.onpy.lightview.engine.sync.DriveSpace
import `in`.onpy.lightview.engine.sync.IntentSecrets
import `in`.onpy.lightview.engine.sync.Intents
import `in`.onpy.lightview.engine.sync.SyncStore
import `in`.onpy.lightview.engine.user.FaceKey
import `in`.onpy.lightview.engine.user.UserData
import `in`.onpy.lightview.engine.user.db.UserDatabase
import `in`.onpy.lightview.engine.work.Activity
import `in`.onpy.lightview.engine.work.Derivations
import `in`.onpy.lightview.engine.work.WorkAttempts
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.minutes

/**
 * One instance per process, owned by the app's `Application` ([EngineHost]), as the catalog has a
 * single writer. All background work is one [pipeline] of stages, one at a time, whoever runs it.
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
    /** What smart features found in photos; see [DerivedStore]. */
    derived: DerivedDatabase,
    private val settingsStore: SettingsStore,
    private val workManager: WorkManager,
    /** Schedules the user's job; tests pass one that declines, so WorkManager runs the work. */
    private val userJobs: UserJobs = UserJobs { unmetered, bytes -> TransferJobs.schedule(context, unmetered, bytes) },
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
    /** The models smart features may download; tests offer fake packs from a local server. */
    modelCatalog: ModelCatalog = ModelCatalog.RELEASE,
    /** Hosts and schemes model files may come from; tests add their local server. */
    modelHosts: Set<String> = ModelCatalog.HOSTS,
    modelSchemes: Set<String> = setOf("https"),
    /** Runs smart features' models; tests run fakes. */
    modelRuntime: ModelRuntime = OnnxRuntime(),
    /** Decodes kept masters for analysis. */
    pixels: PixelDecoder = AndroidPixels,
) {
    /** What smart features found in photos, with its mirror in the catalog. */
    private val derivedStore = DerivedStore(derived, database, clock) { Log.i(AndroidPreviewCodec.PERF_TAG, it) }

    /** The user's choices; [recover] brings its copy in the catalog up to date. */
    private val userData = UserData(user, database, clock)

    private val storagePause = MutableStateFlow<StorageFull?>(null)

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

    // A failure in one job ends that job alone, never the process, which would take the open app with it.
    private val onDemand =
        CoroutineScope(
            SupervisorJob() + Dispatchers.IO +
                CoroutineExceptionHandler { _, e -> EngineLog.error("engine job failed", e) },
        )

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
            openedOnMobile = { DataKind.Opened in live.value.onMobile },
            isMetered = ::isMeteredNetwork,
        )

    // Running work checks these before each file, so a pause or a switch to mobile data stops it at once.
    private val live = MutableStateFlow(EngineSettings())

    private val settingsLock = Mutex()

    /** Notifications about what only the user can fix. */
    private val alerts = AccessAlerts(context, database, drive, clock)

    /** The user's backup key. */
    private val backupKeys =
        BackupKeys(
            SecretStore(File(context.noBackupFilesDir, "backup.key.enc")),
            UnlockedSecretStore(context, File(context.noBackupFilesDir, "backup.passphrase.enc")),
        )

    private val libraryBackup = LibraryBackup(database, kept, userData, files, clock, derivedStore::forget)

    private val requests = PipelineRequests(File(context.noBackupFilesDir, "pipeline.json"))

    /** What this device knows of the library's files in Drive's hidden folder. */
    private val syncStore = SyncStore(user)

    /** What the user is told once, in the Finished channel: sync's milestones, backups to a file. */
    private val milestones = Milestones(context, syncStore)

    /** The user's choices kept in step with the library's other devices, through Drive's hidden folder. */
    val sync: LibrarySync =
        LibrarySync(
            context,
            DriveAppData(
                drive.appData,
                driveApi,
                log = EngineLog::debug,
            ),
            userData,
            syncStore,
            device = { deviceInfo(context) },
            backupKeys,
            SecretStore(File(context.noBackupFilesDir, "sync.key.enc")),
            clock,
            settings = { live.value },
            backup = libraryBackup,
            budget = { budget },
            previewsSince = { previewsSince(live.value) },
            requests = requests,
            intents = Intents(user, intentSecrets(context), clock),
            ask = ::ask,
            askLater = ::askLater,
            pipeline = { pipeline.status },
            dailyLimit = ::dailyLimit,
            milestones = milestones,
            walkedInFull = { database.scanRunQueries.walkedInFull().executeAsOne() },
        )

    /** The user's marks and albums; each change is synced soon. */
    val choices = Choices(database, userData, sync::requestSoon)

    /**
     * Who is in which photo, and the user's changes to people: its mirror is made again
     * whenever faces or choices about people change ([recover]); each change is synced soon.
     */
    val people = People(derivedStore, database, userData.people, changed = sync::requestSoon)

    /** Backups to a file, and restoring them by merging. */
    val backups =
        Backups(
            libraryBackup,
            backupKeys,
            resolver,
            clock,
            appVersion(context),
            OwnerTasks(context),
            milestones,
            sync::keyChanged,
            sync::keyShown,
        )

    private val faceCrops = FaceCrops(File(context.cacheDir, "faces"), files)

    /** [face]'s round picture, cut from its photo's kept preview; null while there is none. */
    suspend fun faceImage(face: FaceKey): File? =
        withContext(Dispatchers.IO) { people.contentOf(face.toString())?.let { faceCrops.crop(face, it) } }

    /** Smart features' model files, in no-backup storage. */
    private val models = Models(File(context.noBackupFilesDir, MODELS), modelCatalog)

    /** Smart features on this phone: what each is, downloading and removing it. */
    val smartFeatures =
        SmartFeatures(
            modelCatalog,
            models,
            ModelFetcher(
                models,
                freeBytes = { StatFs(context.noBackupFilesDir.path).availableBytes },
                hosts = modelHosts,
                schemes = modelSchemes,
            ),
            derivedStore,
            consented = { it.id in live.value.licencesAccepted },
            changed = { ask(StageId.Analysis) },
        )

    /** Model downloads as the user's own work, in the foreground with their notification. */
    val modelDownloads = ModelDownloads(smartFeatures, OwnerTasks(context), onDemand)

    /**
     * Removes [component]'s models and everything analysis found with them ([SmartFeatures.remove]);
     * false while it downloads.
     */
    suspend fun removeModel(component: Component): Boolean =
        withContext(Dispatchers.IO) { smartFeatures.remove(component) }

    /** Records that the user accepted [component]'s model licence on this phone. */
    suspend fun acceptLicence(component: Component) {
        updateSettings { it.copy(licencesAccepted = it.licencesAccepted + component.id) }
    }

    private val starting = Mutex()

    // Until set, every start tries again, so one failure is not kept for the process.
    @Volatile private var started = false

    /**
     * Readies the engine for work; every caller that runs work awaits it first, and it
     * succeeds once per process, whoever asks first. The constructor does no I/O, so building
     * the engine never blocks on it; this loads the user's settings into [live] (work must
     * follow the saved settings, never the defaults: it would otherwise queue copies needing
     * the charger, or spend under the default limit), brings the stores back to a
     * consistent state ([recover]) and puts the schedule in step with the settings.
     *
     * @throws Exception what stopped it (a full disk, for one); the next call tries again.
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
    private fun recover() {
        // The catalog's copy of the user's choices, which a rebuild or a restore leaves behind.
        userData.syncMirror()
        // Checks for crypt folders kept before the library held them, for other devices' configs.
        onDemand.launch { folders.recordCryptChecks() }
        attempts.closeInterrupted()
        // The previous process's work notification is ongoing, so the user cannot swipe it.
        WorkNotification.clearLeftOver(context)
        // So status counts are right before any run.
        Derivations().record(database)
        // An install a dead process left, and models this release no longer offers, with what
        // was found by them: a new pack version re-derives once the user downloads it.
        models.cleanUp().forEach { derivedStore.forget(it.analysis) }
        // The catalog's copy of what analysis did, which a rebuild leaves empty.
        derivedStore.mirror()
        // People's mirror: now, at once after a choice about people (here or synced), and while
        // analysis keeps adding faces at most every REGROUP_EVERY, so regrouping doesn't take the
        // CPU from analysis batch after batch. A failed pass (a bug) is logged, and the next
        // change tries again rather than ending them all.
        val regroup = Channel<Unit>(Channel.CONFLATED)
        onDemand.launch { userData.peopleChanges.collect { regroup.send(Unit) } }
        onDemand.launch {
            derivedStore.facesChanges
                .drop(1)
                .sample(REGROUP_EVERY)
                .collect { regroup.send(Unit) }
        }
        onDemand.launch {
            for (ask in regroup) {
                try {
                    val started = SystemClock.elapsedRealtime()
                    people.refresh()
                    Log.i(AndroidPreviewCodec.PERF_TAG, "people regrouped ${SystemClock.elapsedRealtime() - started}ms")
                } catch (e: Exception) {
                    EngineLog.error("people refresh failed", e)
                }
            }
        }
        onDemand.launch { reliability.recordExits() }
        onDemand.launch { alerts.check() }
        // The schedule follows the settings even if a process died between a change and
        // its effects: periodic runs with the current rules, and a timed pause's resume.
        onDemand.launch {
            val settings = live.value
            // UPDATE, so the work already scheduled takes the current period and network.
            Scheduler.schedulePeriodic(workManager, settings.onMobile, ExistingPeriodicWorkPolicy.UPDATE)
            val until = settings.pausedUntil ?: return@launch
            // A timed pause whose resume job did not run (the app was closed, Doze) ends now.
            if (until.isAfter(clock.instant())) {
                ResumeWork.schedule(workManager, Duration.between(clock.instant(), until))
            } else {
                updateSettings { it.copy(downloadsPaused = false, pausedUntil = null) }
            }
        }
    }

    private fun previewWindow(settings: EngineSettings): Long? =
        previewsSince(settings).takeIf { it != Long.MIN_VALUE && it != Long.MAX_VALUE }

    private fun previewsSince(settings: EngineSettings) =
        settings.previewScope.since(LocalDateTime.now(clock.withZone(ZoneId.systemDefault())))

    /** Read-only views of the catalog for browsing. */
    val library = Library(database, files)

    val issues =
        Issues(database, kept, files, attempts.maxAttempts, previews::retryMasters) {
            withContext(Dispatchers.IO) { workAgain() }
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
            userData::hidesFolders,
            derivedStore::forget,
        )

    suspend fun repair(target: RepairTarget, kinds: Set<RepairKind>): Int {
        val touched = maintenance.run(target, kinds)
        if (touched > 0) withContext(Dispatchers.IO) { workAgain() }
        return touched
    }

    private fun workAgain() {
        ask(StageId.Details)
        ask(StageId.Local)
        ask(StageId.Previews)
        ask(StageId.Analysis)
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
            userData,
            sync::requestSoon,
            SecretStore(File(context.noBackupFilesDir, "crypt.conf.enc")),
            drive,
            sources,
            driveApi,
        )

    /** The pipeline's stages over the library's folders. */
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
            reads,
            attempts,
            activity,
            storage,
            clock,
            requests,
            loadPlaces = { context.bundledPlaces() },
            previewsSince = { previewsSince(live.value) },
            dailyLimit = ::dailyLimit,
            covered = sync::covered,
            freshen = sync::freshen,
            storagePaused = { storagePause.value = it },
            alert = { alerts.check() },
        )

    /** The pipeline's stages, in [StageId] order. */
    private val pipelineStages =
        listOf(
            sync.keysStage,
            sync.choices,
            stages.walk,
            sync.fetchDetails,
            sync.fetchPreviews,
            stages.details,
            stages.local,
            stages.previews,
            sync.upload,
            sync.copy,
            Analysis(
                database,
                derivedStore,
                models,
                modelRuntime,
                pixels,
                files,
                attempts,
                activity,
                clock,
                unloadable = smartFeatures::unloadable,
            ),
        )

    /** All background work, one stage at a time; see [Pipeline]. */
    val pipeline: Pipeline =
        Pipeline(
            pipelineStages,
            rules = { rules(live.value) },
            conditions = ::conditions,
            clock = clock,
            failed = { stage, e -> EngineLog.error("stage $stage failed", e) },
            intents = sync::intentStates,
            looked = ::endGrant,
        )

    private val statusFeed =
        StatusFeed(
            database,
            kept,
            settingsStore,
            workManager,
            pipeline.status,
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
    private fun rules(settings: EngineSettings): Rules {
        val asks = requests.get()
        return Rules(
            paused = settings.downloadsPaused,
            pausedUntil = settings.pausedUntil,
            onMobile = settings.onMobile + asks.mobileOnce?.liveAt(clock.instant()).orEmpty(),
            previewsWhileCharging = settings.mastersWhileChargingOnly && !asks.previewsNow,
            backupsWhileCharging = settings.backupsWhileChargingOnly,
            analysisWhileCharging = settings.analysisWhileChargingOnly,
        )
    }

    /**
     * Ends what of the user's one-off mobile-data grant a pipeline step begun at [at] found
     * done ([MobileGrant.after]), from the [stages] with work it saw. A grant ended wakes the
     * app's loop, so the next step, and the status, show what waits for Wi-Fi now.
     */
    private fun endGrant(stages: List<StageState>, at: Instant) {
        val grant = requests.get().mobileOnce ?: return
        val left = grant.after(stages, at)
        if (left == grant) return
        requests.update { it.copy(mobileOnce = it.mobileOnce?.after(stages, at)) }
        wake.trySend(Unit)
    }

    /** The network and power, as Android's callbacks report them: read before every file. */
    private val signals by lazy { PhoneSignals(context) }

    private fun conditions(): Conditions {
        val low = storage.check()
        storagePause.value = low
        val phone = signals.now.value
        return Conditions(
            signedIn = drive.account.value != null || !folders.hasDriveFolders(),
            online = phone.online,
            metered = phone.metered,
            onCharger = phone.onCharger,
            storageLow = low != null,
            batteryLow = phone.batteryLow,
            budgetLeft = budget.roomToday(),
            budgetResetsAt = dailyLimit().resetsAt,
        )
    }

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

    /** Wakes the app's loop ([workWhileOpen]) when something is asked for, or the network changes ([followTheApp]). */
    private val wake = Channel<Unit>(Channel.CONFLATED)

    /**
     * Whether the app is in front, where its own loop runs the pipeline ([followTheApp]): as
     * Android reports it the moment it comes and goes, not when its loop starts or ends, a
     * file later.
     */
    internal val inFront: Boolean
        get() =
            ProcessLifecycleOwner
                .get()
                .lifecycle.currentState
                .isAtLeast(Lifecycle.State.STARTED)

    /**
     * Asks for [stage]'s work: a running slice of a later stage yields to it, the app's loop
     * wakes, and with the app closed a background run is queued.
     */
    private fun ask(stage: StageId) {
        pipeline.request(stage)
        wake.trySend(Unit)
        if (!inFront) onDemand.launch { Scheduler.runNow(workManager) }
    }

    /**
     * Asks for [stage]'s work once [after] has passed: choices soon after a change. Then it
     * is asked for ([ask]), with the app in front or not by then; closed now, a background
     * run is queued for then too, in case the process is frozen meanwhile. A run ending, or
     * the app leaving, before then queues a follow-up for it (the stage's
     * [Pipeline.Stage.later], which [Pipeline.left] asks afresh), so nothing is lost.
     */
    private fun askLater(stage: StageId, after: Duration) {
        onDemand.launch {
            if (!inFront) Scheduler.runNow(workManager, delay = after)
            delay(after.toMillis())
            ask(stage)
        }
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
        if (hasDriveFolders) walkNow()
        return result
    }

    suspend fun addDriveFolder(folderId: String, name: String, encryption: Encryption): AddFolderResult =
        withContext(Dispatchers.IO) { folders.addDrive(folderId, name, encryption) }
            .also { if (it is AddFolderResult.Added) walkNow() }

    suspend fun reconnectFolder(sourceId: Long, folderId: String, encryption: Encryption): AddFolderResult =
        withContext(Dispatchers.IO) { folders.reconnect(sourceId, folderId, encryption) }
            .also { if (it is AddFolderResult.Added) walkNow() }

    internal suspend fun addFolder(kind: String, root: String, name: String): AddFolderResult =
        withContext(Dispatchers.IO) { folders.add(kind, root, name) }
            .also { if (it is AddFolderResult.Added) walkNow() }

    /** Hidden files are never deleted and keep their user data. */
    suspend fun resolveHeldSweep(sourceId: Long, hide: Boolean): Long =
        withContext(Dispatchers.IO) { Scanner(database, clock).resolveHeldSweep(sourceId, hide) }

    suspend fun showFolder(key: String): ShowFolderResult =
        withContext(Dispatchers.IO) { folders.show(key) }
            .also { if (it is ShowFolderResult.Shown) walkNow() }

    suspend fun driveSpace(): DriveSpace? = sync.driveSpace()

    /**
     * Starts indexing now, as the user's job, which runs until the library is indexed
     * (Android 14+; an expedited run before): every folder not listed since now is listed,
     * then details are read. [onMobileData]: the user said yes to "Use mobile data?"
     * ([mobileConsentNeeded]), so the kinds it named may use mobile data for this work
     * ([allowOnce]). Call from the visible app.
     */
    suspend fun indexNow(onMobileData: Boolean = false): Start =
        startOwnerJob(NowAction.Check, onMobileData) { it.copy(walkSince = clock.instant()) }

    /**
     * Reads the details of files already listed, without listing folders again: for
     * files that have waited, when a fresh listing would only delay them. [onMobileData]
     * as for [indexNow]. Call from the visible app.
     */
    suspend fun readDetailsNow(onMobileData: Boolean = false): Start =
        startOwnerJob(NowAction.ReadDetails, onMobileData) { it }

    /**
     * Downloads every preview in the user's scope now, whatever the charging setting, as
     * the user's job (Android 14+; an expedited run before). The daily limit still
     * applies. [onMobileData] as for [indexNow]. Call from the visible app.
     */
    suspend fun downloadPreviewsNow(onMobileData: Boolean = false): Start =
        startOwnerJob(NowAction.DownloadPreviews, onMobileData) {
            it.copy(previewsNow = true)
        }

    /**
     * Syncs collections now, then what this device backs up and fetches, as the pipeline
     * runs them ([LibrarySync.syncNow]); [onMobileData] as for [indexNow]. Returns at once
     * with sync's status now.
     */
    suspend fun syncNow(onMobileData: Boolean = false): SyncStatus {
        val allowing = if (onMobileData) allowOnce(NowAction.Sync) else null
        return withContext(Dispatchers.IO) {
            // The work asked for before the grant is written, as for the user's job (startOwnerJob).
            sync.syncNow().also { allowing?.let(requests::update) }
        }
    }

    /**
     * The kinds of work [action] would use mobile data for if started now, which the user
     * hasn't allowed on mobile data ([NowAction.consentNeeded]): the app asks "Use mobile
     * data?" about these first. A network that is metered but offline asks nothing.
     */
    suspend fun mobileConsentNeeded(action: NowAction): Set<DataKind> =
        withContext(Dispatchers.IO) {
            val phone = signals.now.value
            action.consentNeeded(phone.online && phone.metered, rules(live.value).onMobile) { id ->
                pipelineStages.any { it.id == id && hasWork(it) }
            }
        }

    /** Whether [stage] has work now; one whose count fails (a bug, which the pipeline reports) counts as having some, so the user is asked. */
    private suspend fun hasWork(stage: Pipeline.Stage): Boolean =
        try {
            stage.pending() != null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            true
        }

    /**
     * What lets the kinds [action] needs consent for now ([mobileConsentNeeded]) use mobile
     * data for the work there is now, until it is done, waits for the limit or the charger,
     * or the day ends ([MobileGrant]): applied in the same update that records the work
     * asked for, and stamped as it is written, so the step that ends the grant has seen it.
     */
    private suspend fun allowOnce(action: NowAction): (Asks) -> Asks {
        val kinds = mobileConsentNeeded(action)
        if (kinds.isEmpty()) return { it }
        val until = dailyLimit().resetsAt
        return { it.copy(mobileOnce = MobileGrant.given(it.mobileOnce, kinds, clock.instant(), until)) }
    }

    /** A walk of every folder, without the user's job: a folder added, or signing in. */
    private suspend fun walkNow() {
        resumed()
        withContext(Dispatchers.IO) { requests.update { it.copy(walkSince = clock.instant()) } }
        ask(StageId.Walk)
    }

    /** Signed out while the library has Drive folders: nothing can be read until the user signs in. */
    private suspend fun signedOutOfDrive(): Boolean =
        drive.account.value == null && withContext(Dispatchers.IO) { folders.hasDriveFolders() }

    /**
     * Records the user's [asks], asks for [action]'s stages, and runs the pipeline as the user's
     * job, which does [action]'s work; with [onMobileData] the kinds it needs consent for
     * may use mobile data once ([allowOnce]). The job waits for Wi-Fi only when none of its
     * kinds may use mobile data. Asking for work is asking for downloads, so it also ends a
     * pause.
     */
    private suspend fun startOwnerJob(action: NowAction, onMobileData: Boolean, asks: (Asks) -> Asks): Start {
        if (signedOutOfDrive()) return Start.SignedOut
        val settings = resumed()
        val allowing = if (onMobileData) allowOnce(action) else { it -> it }
        withContext(Dispatchers.IO) {
            // Asked for before the grant is written: a step between them would see the grant
            // without the work, and end it.
            action.stages.forEach(pipeline::request)
            requests.update { allowing(asks(it)) }
            wake.trySend(Unit)
            val onMobile = rules(settings).onMobile
            if (!userJobs.schedule(action.kinds.none { it in onMobile }, ownerJobBytes(settings))) {
                Scheduler.runNow(workManager, expedited = true)
            }
        }
        return Start.Started
    }

    /** What the user's job may download, for the system to size it: details left, and previews within the limit. */
    private suspend fun ownerJobBytes(settings: EngineSettings): Long {
        val details =
            database.workQueries
                .folderProgress(previewsSince(settings))
                .executeAsList()
                .sumOf { it.pending }
        val previews = previewEstimates().first { it.scope == settings.previewScope }.downloadBytes
        return minOf(details * TYPICAL_HEADER_BYTES + previews, budget.roomToday())
    }

    // Asking for work is asking for downloads, so it also ends a pause.
    private suspend fun resumed() = updateSettings { it.copy(downloadsPaused = false, pausedUntil = null) }

    /**
     * Runs the pipeline as background work until [deadline], showing its progress in
     * [notification]: a worker's run, or the user's job's. While another run holds the
     * pipeline, it does as [turn] says: quits, waits for that run to end, or (the user's
     * job) takes its turn, and the run holding it yields. Logs each slice to logcat, as it
     * ends (a frozen process never reaches the end), and how the run ended in [log], a pause
     * never as a failure, and queues the follow-up the outcome calls for ([queueFollowUp]),
     * except a retry: both callers, a worker and the job, retry themselves with backoff.
     * Ending, it wakes the app's loop, which found the pipeline busy. [systemJob]: the
     * analysis job's run ([AnalysisJobs]), the only one where analysis may run.
     */
    internal suspend fun runInBackground(
        deadline: Instant,
        log: Reliability.Run,
        notification: WorkNotification,
        turn: Pipeline.Turn,
        systemJob: Boolean,
    ): RunOutcome =
        coroutineScope {
            val shown = launch { pipeline.status.collect(notification::show) }
            val slices = mutableListOf<String>()
            val outcome: RunOutcome
            try {
                outcome =
                    withContext(Dispatchers.IO) {
                        pipeline.run(deadline, turn, systemJob) { stage, slice ->
                            val note = note(stage, slice)
                            slices += note
                            EngineLog.info("background: $note")
                        }
                    }
            } finally {
                shown.cancel()
                wake.trySend(Unit)
            }
            log.finish(
                when (outcome) {
                    is RunOutcome.Paused -> Reliability.Outcome.Paused
                    is RunOutcome.More -> Reliability.Outcome.More
                    RunOutcome.Retry -> Reliability.Outcome.Waiting
                    else -> Reliability.Outcome.Done
                },
                (slices.distinct() + listOfNotNull(waits(outcome))).joinToString(" · ").ifEmpty { null },
            )
            withContext(Dispatchers.IO) {
                // The analysis job queues its own next start once it has finished.
                if (outcome != RunOutcome.Retry) queueFollowUp(outcome, queueAnalysis = !systemJob)
            }
            outcome
        }

    /**
     * Queues the follow-up a run that ended in [outcome] calls for ([nextRequest]). None while
     * the app is in front: its loop goes on with the work, and queues the follow-up for what
     * is left as the app leaves ([followTheApp]), so a worker's run neither chains another
     * nor comes back while the app is open. A [RunOutcome.Busy] one, only a safety net, never
     * replaces a run already waiting ([Scheduler.after]). Analysis's own job is queued in
     * front too, with [queueAnalysis] ([AnalysisJobs.after]). Blocks; call on an IO thread.
     */
    private fun queueFollowUp(outcome: RunOutcome, queueAnalysis: Boolean = true) {
        val rules = rules(live.value)
        // Analysis's own job even with the app in front: its loop never runs analysis.
        if (queueAnalysis) AnalysisJobs.after(context, outcome, rules.analysisWhileCharging, clock.instant())
        if (inFront) return
        Scheduler.after(
            workManager,
            nextRequest(outcome, rules, clock.instant()),
            replaceWaiting =
                outcome != RunOutcome.Busy,
        )
    }

    /**
     * Queues the analysis job's next start, if [outcome] leaves analysis to do; [replace]
     * schedules it afresh, as the job itself does once it has finished ([AnalysisJobs.after]).
     */
    internal suspend fun queueAnalysisAfter(outcome: RunOutcome, replace: Boolean = false) =
        withContext(Dispatchers.IO) {
            AnalysisJobs.after(context, outcome, rules(live.value).analysisWhileCharging, clock.instant(), replace)
        }

    /** A slice in the run log and logcat: the stage and how it ended, never a file's name. */
    private fun note(stage: StageId, slice: Pipeline.Slice): String =
        when (slice) {
            Pipeline.Slice.Done -> "${stage.name} done"
            Pipeline.Slice.More -> "${stage.name}, more left"
            is Pipeline.Slice.Waiting -> "${stage.name} waiting: ${slice.why::class.simpleName}"
            is Pipeline.Slice.Problem -> "${stage.name}: ${slice.note}"
        }

    /** What a run left waiting, for the run log. */
    private fun waits(outcome: RunOutcome): String? =
        when (outcome) {
            // Only a run that awaits its turn gets this far busy (a worker in front quits before).
            RunOutcome.Busy -> {
                "waited for the run under way"
            }

            is RunOutcome.WaitFor -> {
                (
                    outcome.waits.map { (stage, wait) -> "${stage.name} waits: ${wait::class.simpleName}" } +
                        outcome.later.keys.map { "${it.name} held back" }
                ).joinToString()
            }

            else -> {
                null
            }
        }

    /**
     * Runs the pipeline while the app is on screen, in one run for as long as it has work,
     * and waits for something to be asked for, the network to change ([wake]), or a minute,
     * when nothing can run: the open app has no job quota, so it is the surest window
     * Android gives. The user's job takes
     * its turn at once: the app's run yields to it ([Pipeline.run]), and finds it busy until
     * it ends. It runs while the app is in front ([followTheApp]) and is cancelled when it
     * leaves; a background run is then queued for what is left ([followTheApp]).
     */
    private suspend fun workWhileOpen() {
        // The same notification background runs show, kept across back-to-back runs so it
        // doesn't flicker, and gone once the loop has nothing it can run.
        var notification: WorkNotification? = null
        try {
            while (true) {
                val shown = notification ?: WorkNotification(context).also { notification = it }
                var sliced = false
                val outcome =
                    coroutineScope {
                        val showing = launch { pipeline.status.collect(shown::show) }
                        try {
                            pipeline.run(Instant.MAX) { stage, slice ->
                                sliced = true
                                EngineLog.info("app: ${note(stage, slice)}")
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            // Stages' own failures stay in the pipeline; this is the loop's (the
                            // phone's state unreadable): the loop waits and looks again.
                            EngineLog.error("app's run failed", e)
                            RunOutcome.Retry
                        } finally {
                            showing.cancel()
                        }
                    }
                // Only a run that did something: the loop looks again every minute while idle.
                if (sliced) EngineLog.info("app run ended: $outcome")
                // The open app never runs analysis: what it left goes to analysis's own job.
                try {
                    queueAnalysisAfter(outcome)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    EngineLog.error("analysis job not queued", e)
                }
                if (outcome !is RunOutcome.More) {
                    shown.dismiss()
                    notification = null
                    withTimeoutOrNull(OPEN_IDLE.toMillis()) { wake.receive() }
                }
            }
        } finally {
            notification?.dismiss()
        }
    }

    /**
     * Works while any of the app's screens is started, as Android reports it, so neither
     * the UI nor the contract starts or stops it.
     *
     * As the app leaves, a background run is queued for what is left ([Pipeline.left]), under
     * what it waits for, as after a worker's run, and none when nothing is: then, not when
     * the loop ends, as a cancelled run finishes its file first and the process may be frozen
     * before then, still holding the pipeline. A background run queued then waits for it to
     * end ([Pipeline.Turn.Await]), in the foreground with its notification when allowed; its
     * job unfreezes the process, so the file ends.
     * Coming back meanwhile, the loop starts again once the old one has ended, as
     * [repeatOnLifecycle] runs one block at a time.
     */
    private fun followTheApp() {
        onDemand.launch(Dispatchers.Main) {
            start()
            val lifecycle = ProcessLifecycleOwner.get().lifecycle
            lifecycle.addObserver(
                LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_STOP) onDemand.launch { queueFollowUp(pipeline.left()) }
                },
            )
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                withContext(Dispatchers.IO) {
                    sync.opened()
                    coroutineScope {
                        // A new network changes what may run and what each stage waits for:
                        // the loop looks again at once, for the status too, not a minute on.
                        launch {
                            signals.now
                                .map { it.network }
                                .distinctUntilChanged()
                                .drop(1)
                                .collect { wake.trySend(Unit) }
                        }
                        workWhileOpen()
                    }
                }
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
        if (rulesChanged) Scheduler.schedulePeriodic(workManager, after.onMobile, ExistingPeriodicWorkPolicy.UPDATE)
        if (after.analysisWhileChargingOnly != before.analysisWhileChargingOnly) {
            AnalysisJobs.chargingChanged(context, after.analysisWhileChargingOnly)
        }
        val moreWork =
            before.downloadsPaused ||
                rulesChanged ||
                after.analysisWhileChargingOnly != before.analysisWhileChargingOnly ||
                after.previewScope != before.previewScope ||
                after.syncBackup > before.syncBackup
        if (!after.downloadsPaused && moreWork) {
            wake.trySend(Unit)
            if (!inFront) Scheduler.runNow(workManager)
        }
        if (after.pausedUntil != before.pausedUntil) {
            after.pausedUntil?.let { ResumeWork.schedule(workManager, Duration.between(clock.instant(), it)) }
                ?: ResumeWork.cancel(workManager)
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

    /** Space the app takes on the phone, by what it holds; see [PhoneStorage.use]. */
    suspend fun storage(): StorageUse = phoneStorage.use()

    /** Empties the original cache, which costs only downloads again; the bytes it freed. */
    suspend fun clearOriginalCache(): Long = phoneStorage.clearOriginalCache()

    /**
     * The diagnostics the user shares, as one text file ready for the share sheet: [preface]
     * (the app's own summary), the report of the library's and the device's state, then the
     * engine's log ([EngineLog]). None of it names a file, folder or device ([DiagnosticsReport]).
     * A file, not text: the log is too long for a share's text.
     *
     * @throws java.io.IOException when the file can't be written (the phone is full).
     */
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
                userData,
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

    private fun isMeteredNetwork() = context.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered

    fun status(): Flow<EngineStatus> = statusFlows.status

    /** The settings now, then each change, for the app (contract v2). */
    fun settingsChanges(): Flow<EngineSettings> = settingsStore.settings.distinctUntilChanged()

    /** The library's state as the app shows it; see [EngineStatusFlows.libraryStatus]. */
    fun libraryStatus(): Flow<LibraryStatus> = statusFlows.libraryStatus()

    private val statusFlows by lazy {
        EngineStatusFlows(
            statusFeed,
            library,
            drive,
            health,
            signals.now,
            onDemand,
            clock,
        )
    }

    companion object {
        /** How long the open app waits for something to be asked before looking for work again. */
        private val OPEN_IDLE = Duration.ofMinutes(1)

        /** While analysis adds faces, how often People regroups at most. */
        private val REGROUP_EVERY = 1.minutes

        /** Download estimate per file's metadata: measured about 130 KB on the fixtures. */
        private const val TYPICAL_HEADER_BYTES = 150_000L

        /** Storage estimate per master before any is kept; measured about 90 KB on the fixtures. */
        private const val TYPICAL_MASTER_BYTES = 100_000.0

        /** A 543 MB fixture video read under 1 MB for its frame. */
        private const val TYPICAL_VIDEO_FRAME_BYTES = 2_000_000L

        /**
         * Creates the engine. Call once per process, from the app's [EngineHost], and
         * off the main thread: it opens and may migrate the databases. It then starts
         * ([start]) and works while the app is in front ([followTheApp]).
         */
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

/** Who this device is, as its entry in Drive tells the library's other devices: the name the user gave it, else its model. */
private fun deviceInfo(context: Context): DeviceInfo {
    val model = Build.MODEL.orEmpty()
    val name = Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
    return DeviceInfo(name?.takeIf { it.isNotBlank() } ?: model, model, appVersion(context))
}

// One file per intent under the Keystore, so one that can't be read never costs another.
private fun intentSecrets(context: Context): IntentSecrets {
    val dir = File(context.noBackupFilesDir, "sync.intents")
    // The one file every secret shared before; never released.
    File(context.noBackupFilesDir, "sync.intents.enc").delete()

    fun store(name: String) = SecretStore(File(dir, "$name$SECRET"))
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

/** The logcat tag of the engine's run log and failures. */
internal const val TAG = "LightView"
