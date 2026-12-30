// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine

import app.cash.sqldelight.coroutines.asFlow
import `in`.onpy.lightview.engine.backup.file.BackupFile
import `in`.onpy.lightview.engine.backup.file.BackupMerger
import `in`.onpy.lightview.engine.backup.file.BackupWriter
import `in`.onpy.lightview.engine.backup.file.SyncItems
import `in`.onpy.lightview.engine.backup.keys.BackupKeys
import `in`.onpy.lightview.engine.backup.sync.JoinedLibrary
import `in`.onpy.lightview.engine.backup.sync.Sync
import `in`.onpy.lightview.engine.backup.sync.SyncEngines
import `in`.onpy.lightview.engine.backup.sync.SyncShared
import `in`.onpy.lightview.engine.backup.sync.SyncState
import `in`.onpy.lightview.engine.backup.sync.SyncStatus
import `in`.onpy.lightview.engine.backup.sync.space.DriveAppData
import `in`.onpy.lightview.engine.backup.sync.state.Intents
import `in`.onpy.lightview.engine.backup.sync.state.SyncStore
import `in`.onpy.lightview.engine.browse.search.Search
import `in`.onpy.lightview.engine.browse.search.SearchIndex
import `in`.onpy.lightview.engine.browse.timeline.PeopleFaces
import `in`.onpy.lightview.engine.browse.timeline.PhoneItems
import `in`.onpy.lightview.engine.browse.timeline.PhoneTrash
import `in`.onpy.lightview.engine.browse.timeline.Timeline
import `in`.onpy.lightview.engine.browse.timeline.TrashContents
import `in`.onpy.lightview.engine.browse.viewer.Exports
import `in`.onpy.lightview.engine.browse.viewer.OwnerReadRules
import `in`.onpy.lightview.engine.browse.viewer.Viewer
import `in`.onpy.lightview.engine.common.Today
import `in`.onpy.lightview.engine.data.choices.Choices
import `in`.onpy.lightview.engine.data.choices.ItemsChange
import `in`.onpy.lightview.engine.data.choices.Mark
import `in`.onpy.lightview.engine.data.db.Databases
import `in`.onpy.lightview.engine.data.db.LocalStorage
import `in`.onpy.lightview.engine.data.db.StorageFull
import `in`.onpy.lightview.engine.library.LibraryWork
import `in`.onpy.lightview.engine.library.connections.Accounts
import `in`.onpy.lightview.engine.library.connections.CryptConfigs
import `in`.onpy.lightview.engine.library.connections.Sources
import `in`.onpy.lightview.engine.library.details.DetailsStage
import `in`.onpy.lightview.engine.library.details.MetadataProcessor
import `in`.onpy.lightview.engine.library.details.PlaceProcessor
import `in`.onpy.lightview.engine.library.details.detailsDownloadBytes
import `in`.onpy.lightview.engine.library.folders.Folders
import `in`.onpy.lightview.engine.library.folders.LibrarySourceRows
import `in`.onpy.lightview.engine.library.folders.Subfolders
import `in`.onpy.lightview.engine.library.previews.KeptMasters
import `in`.onpy.lightview.engine.library.previews.MasterReader
import `in`.onpy.lightview.engine.library.previews.Masters
import `in`.onpy.lightview.engine.library.previews.PreviewEstimates
import `in`.onpy.lightview.engine.library.previews.PreviewsStage
import `in`.onpy.lightview.engine.library.previews.Thumbnails
import `in`.onpy.lightview.engine.library.scan.Feed
import `in`.onpy.lightview.engine.library.scan.PhoneIndex
import `in`.onpy.lightview.engine.library.scan.Scanner
import `in`.onpy.lightview.engine.library.scan.Sweep
import `in`.onpy.lightview.engine.library.scan.WalkStage
import `in`.onpy.lightview.engine.library.tidy.ArchivedPreviews
import `in`.onpy.lightview.engine.library.tidy.DatabaseUpkeep
import `in`.onpy.lightview.engine.library.tidy.DeriveStage
import `in`.onpy.lightview.engine.library.tidy.GoneDeletion
import `in`.onpy.lightview.engine.library.tidy.Repairs
import `in`.onpy.lightview.engine.library.tidy.Retention
import `in`.onpy.lightview.engine.library.tidy.TidyStage
import `in`.onpy.lightview.engine.media.places.PlaceTable
import `in`.onpy.lightview.engine.media.tags.GeoPoint
import `in`.onpy.lightview.engine.models.ModelFetcher
import `in`.onpy.lightview.engine.models.Models
import `in`.onpy.lightview.engine.smart.ModelDownloads
import `in`.onpy.lightview.engine.smart.ModelWants
import `in`.onpy.lightview.engine.smart.SmartFeatures
import `in`.onpy.lightview.engine.smart.SmartFeaturesOnPhone
import `in`.onpy.lightview.engine.smart.analysis.Analysis
import `in`.onpy.lightview.engine.smart.analysis.Device
import `in`.onpy.lightview.engine.smart.analysis.PhotoPixels
import `in`.onpy.lightview.engine.smart.analysis.Towers
import `in`.onpy.lightview.engine.smart.analysis.backgroundThread
import `in`.onpy.lightview.engine.smart.derived.DerivedStore
import `in`.onpy.lightview.engine.smart.people.CoverLooks
import `in`.onpy.lightview.engine.smart.people.People
import `in`.onpy.lightview.engine.smart.photosearch.FirstIndexing
import `in`.onpy.lightview.engine.smart.photosearch.PhotoSearch
import `in`.onpy.lightview.engine.source.FolderKind
import `in`.onpy.lightview.engine.system.diagnostics.Diagnostics
import `in`.onpy.lightview.engine.system.diagnostics.ExitLog
import `in`.onpy.lightview.engine.system.health.Health
import `in`.onpy.lightview.engine.system.health.HealthSettings
import `in`.onpy.lightview.engine.system.health.Issues
import `in`.onpy.lightview.engine.system.settings.Settings
import `in`.onpy.lightview.engine.system.settings.WorkSettingsEffects
import `in`.onpy.lightview.engine.system.status.Status
import `in`.onpy.lightview.engine.system.status.StatusFeed
import `in`.onpy.lightview.engine.system.storage.PhoneStorage
import `in`.onpy.lightview.engine.work.Activity
import `in`.onpy.lightview.engine.work.Conditions
import `in`.onpy.lightview.engine.work.Derivations
import `in`.onpy.lightview.engine.work.LaneAsks
import `in`.onpy.lightview.engine.work.Lanes
import `in`.onpy.lightview.engine.work.NowAction
import `in`.onpy.lightview.engine.work.NowActions
import `in`.onpy.lightview.engine.work.OwnerReadGate
import `in`.onpy.lightview.engine.work.PipelineRequests
import `in`.onpy.lightview.engine.work.StageId
import `in`.onpy.lightview.engine.work.StageRunner
import `in`.onpy.lightview.engine.work.WorkAttempts
import `in`.onpy.lightview.engine.work.WorkLoop
import `in`.onpy.lightview.engine.work.budget.DownloadBudget
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.ZoneId

/**
 * The library engine, built from the [platform]'s ports. One instance per process, as the catalog has a
 * single writer. Background work runs in [lanes], each one at a time whoever runs it; the phone's own
 * photos are indexed apart ([phoneIndex]). [start] recovers what a dead process left, before any work runs.
 *
 * @param activity the reads under way, shown to the user; shared with the platform's own reads of originals.
 */
class Engine(
    private val platform: Platform,
    databases: Databases,
    private val activity: Activity,
    config: EngineConfig = EngineConfig.RELEASE,
) : AutoCloseable {
    private val database = databases.catalog

    private val kept = databases.kept

    private val clock = platform.basics.clock

    private val log = platform.basics.log

    private val io = platform.basics.io

    private val zone = platform.basics.zone

    private val auth = platform.library.auth

    private val today = Today(clock, zone)

    // A failure in one job ends that job alone, never the process, which would take the open app with it.
    private val onDemand =
        CoroutineScope(
            SupervisorJob() + io +
                CoroutineExceptionHandler { _, e -> log.error("engine job failed", e) },
        )

    private val laneAsks = LaneAsks(platform.work.scheduler, platform.work.presence, onDemand)

    private val requests = PipelineRequests(platform.system.files.pipelineRequests)

    val settings: Settings =
        Settings(
            platform.system.prefs,
            today,
            log,
            WorkSettingsEffects(
                schedule = platform.work.scheduler,
                work = laneAsks,
                requests = requests,
                basics = platform.basics,
            ),
        )

    // Declared before what captures them as it is built.
    private val workPrefs = settings.part({ it.work }) { s, work -> s.copy(work = work) }
    private val healthPrefs =
        settings.part({ HealthSettings(it.ignoredHealth, it.work.downloadsPaused) }) { s, h ->
            s.copy(ignoredHealth = h.ignored)
        }

    private val budget =
        DownloadBudget(database, settings.part({ it.dailyLimit }) { s, limit -> s.copy(dailyLimit = limit) }, today)

    private val files = platform.system.files.previews

    private val derivedStore = DerivedStore(databases.derived, database, clock, log)

    private val choices = Choices(databases.user, database, clock, folderRows = LibrarySourceRows(database))

    private val storagePause = MutableStateFlow<StorageFull?>(null)

    private val attempts = WorkAttempts(database, clock)

    private val localStorage = LocalStorage(platform.system.freeSpace)

    /** Reads the user waits for, which background work yields to before each next file. */
    private val ownerReads = OwnerReadGate()

    private val originals = platform.system.browse.originals

    private val thumbnails = Thumbnails(database, kept, files, platform.media.previewCodec, localStorage)

    private val keptMasters = KeptMasters(database, kept, files, thumbnails, attempts, clock)

    private val photoPixels =
        PhotoPixels(
            keptMasters::keptMaster,
            { keptMasters.again(listOf(it)) },
            platform.smart.pixels,
            platform.smart.phoneOriginals,
            database,
        )

    private val previews =
        Masters(
            database,
            keptMasters,
            MasterReader(platform.media.previewCodec),
            StageRunner(attempts, activity, localStorage, Masters.PARALLEL, io),
            activity,
            clock,
        )

    private val previewEstimates = PreviewEstimates(database, kept, today, io)

    val storage = PhoneStorage(platform.system.files.root, originals, io, previewEstimates, settings)

    private val backupKeys = BackupKeys(platform.backup.key, platform.backup.passphrase)

    private val backupWriter = BackupWriter(database, kept, choices, files, clock)

    private val backupMerger = BackupMerger(database, kept, choices, files, clock)

    private val syncStore = SyncStore(databases.user)

    private val device =
        Device(
            platform.system.files.xnnpack,
            platform.smart.phoneLoad,
            platform.system.build.versionCode,
            platform.system.build.fingerprint,
            log,
        )

    private val joined = JoinedLibrary(platform.backup.syncKey, backupKeys)

    private val syncState =
        SyncState(
            syncStore,
            joined,
            backupKeys,
            platform.backup.notices,
            walkedInFull = { database.scanRunQueries.walkedInFull().executeAsOne() },
            previewsSince = settings::previewsSince,
        )

    private val syncEngines =
        SyncEngines(
            DriveAppData(auth.appData, config.driveApi, log = log),
            choices,
            syncStore,
            SyncItems(backupWriter, backupMerger, kept.contents, database),
            budget,
            platform.backup.device,
            clock,
        )

    val sync: Sync =
        Sync(
            SyncShared(syncStore, joined, syncState, syncEngines, requests, laneAsks, clock),
            Intents(databases.user, platform.backup.intents, clock),
            backupKeys,
            syncBackup = settings.part({ it.syncBackup }) { s, level -> s.copy(syncBackup = level) },
            previewsSince = settings::previewsSince,
            scope = onDemand,
            log = log,
        )

    val backup = BackupFile(backupKeys, backupWriter, backupMerger, sync.devices::keyChanged, sync.devices::keyShown)

    private val runtime = platform.smart.runtimes.open(device)

    private val models = Models(platform.system.files.models, config.models.plans.catalog.packs)

    private val wants = ModelWants(platform.system.files.modelWants)

    private val features =
        SmartFeatures(
            config.models.plans,
            ModelFetcher(
                models,
                freeBytes = platform.system.freeSpace::availableBytes,
                hosts = config.models.hosts,
                schemes = config.models.schemes,
                floorBytes = LocalStorage.FLOOR_BYTES,
            ),
            derivedStore,
            laneAsks,
            wants,
        )

    private val analysisThread = backgroundThread("lightview-analysis")

    private val regroupThread = backgroundThread("lightview-regroup")

    private val towers = Towers(platform.smart.capable, device)

    internal val analysis =
        Analysis(
            database,
            derivedStore,
            config.models.plans,
            models,
            runtime,
            photoPixels,
            attempts,
            activity,
            clock,
            unloadable = features::unloadable,
            phone = device,
            log = log,
            work = analysisThread,
            towers = towers,
        )

    private val firstIndexing =
        FirstIndexing(derivedStore.images, analysis.counts) {
            val counts = libraryWork.counts()
            val unlisted = if (database.scanRunQueries.listedOnce().executeAsOne()) 0 else 1
            (counts.details + counts.masters).toInt() + unlisted
        }

    private val photoSearch =
        PhotoSearch(
            config.models.plans,
            models,
            runtime,
            features,
            derivedStore.images,
            firstIndexing,
            towers = towers,
            releaseImage = analysis::release,
            scope = onDemand,
            log = log,
        )

    val smartFeatures: SmartFeaturesOnPhone =
        SmartFeaturesOnPhone(
            features,
            ModelDownloads(features, wants, platform.smart.jobs, { platform.work.phone.map { it.online } }, log),
            People(
                derivedStore,
                database,
                choices.people,
                config.models.plans,
                platform.smart.faceImages,
                changed = sync::requestSoon,
                log = log,
            ),
            firstIndexing.progress(),
            derivedStore,
            models,
            removed = {
                tidy.featureRemoved()
                laneAsks.ask(StageId.Tidy)
            },
        )

    private val coverLooks = CoverLooks(derivedStore.looks, config.models.plans, models, runtime, photoPixels, device)

    private val trashContents = TrashContents(database, platform.library.phoneMedia)

    private val searchIndex = SearchIndex(database, smartFeatures.people.moves, trashContents)

    val timeline: Timeline = Timeline(database, files, smartFeatures.people.moves, searchIndex, trashContents, io)

    val peopleFaces: PeopleFaces = PeopleFaces(database, smartFeatures.people.moves, io) { smartFeatures.peopleOn }

    private val places = PlaceTable(platform.media.places)

    private val zoneAt: (GeoPoint) -> ZoneId? = { places().zoneAt(it.latitude, it.longitude) }

    val search: Search = Search(searchIndex, photoSearch, clock, database, loadPlaces = places, io = io)

    val issues =
        Issues(database, kept, choices.problems, files, attempts.maxAttempts, keptMasters::retryMasters, laneAsks)

    private val retention =
        Retention(database, kept, files, choices.folders, choices.problems, derivedStore::forget, clock)

    private val archived = ArchivedPreviews(database, kept, files, choices.marks, clock)

    val repairs = Repairs(database, kept, keptMasters, derivedStore::forget, laneAsks)

    val health =
        Health(
            database,
            issues,
            platform.system.facts,
            budget,
            storagePause,
            healthPrefs,
            platform.basics,
        )

    private val crypt = CryptConfigs(choices.folders, platform.library.cryptConfig)

    val accounts: Accounts =
        Accounts(auth, choices.folders, platform.library.access, database, clock, workPrefs) {
            sync.requestSoon()
            now.walk()
        }

    private val sources =
        Sources(
            database,
            choices.folders,
            crypt,
            accounts,
            config.driveApi,
            platform.library.phoneMedia,
            config.sources,
        )

    private val sweep = Sweep(database, clock)

    private val ownerReadRules =
        OwnerReadRules(database, sources, budget, workPrefs, platform.work.phone, ownerReads)

    val viewer: Viewer =
        Viewer(database, files, previews, ownerReadRules, platform.system.browse, peopleFaces, io)

    val exports: Exports = Exports(database, files, ownerReadRules, platform.system.browse, io)

    val phoneItems: PhoneItems = PhoneItems(database, trashContents, platform.system.browse.display, io)

    val phoneTrash: PhoneTrash = PhoneTrash(database, trashContents, sweep, io)

    val folders =
        Folders(
            database,
            choices.folders,
            Subfolders(database, choices.folders, sweep, files, changed = sync::requestSoon),
            sources,
            crypt,
            changed = sync::requestSoon,
        ) { kind ->
            if (kind == FolderKind.Phone) laneAsks.askPhone() else now.walk()
        }

    private val libraryWork =
        LibraryWork(database, sources, ownerReads, budget, clock, settings::previewsSince) { storagePause.value = it }

    private val placeProcessor = PlaceProcessor(database, places)

    private val derive =
        DeriveStage(libraryWork, placeProcessor, archived, thumbnails, clock, searchIndex::refreshDocs)

    private val tidy =
        TidyStage(
            retention,
            archived,
            kept,
            platform.library.phoneMedia,
            DatabaseUpkeep(databases, clock, derivedStore.poorVectors::any, derivedStore.poorVectors::drop),
            clock,
        )

    private val walkScanner = Scanner(database, clock, activity = activity, io = io)

    private val walk =
        WalkStage(libraryWork, walkScanner, Feed(database, clock, io), requests, laneAsks, clock) { changed ->
            if (changed) derive.catalogChanged()
            tidy.walked()
            accounts.checkAccess()
        }

    private val remoteDetails =
        MetadataProcessor(
            database,
            kept,
            choices.marks,
            zoneAt,
            clock,
            attempts,
            activity,
            zone,
            storage = localStorage,
        )

    private val details = DetailsStage(libraryWork, remoteDetails, sync.others, accounts, derive::catalogChanged)

    private val pipelineStages =
        sync.stages +
            listOf(walk, details, derive, PreviewsStage(libraryWork, previews), analysis, tidy)

    val now: NowActions =
        NowActions(
            pipelineStages,
            requests,
            laneAsks,
            platform.work.scheduler,
            platform.work.phone,
            workPrefs,
            budget = budget,
            remote =
                object : NowActions.Remote {
                    override suspend fun present() = withContext(io) { libraryWork.remote().isNotEmpty() }

                    override suspend fun signedOut() = withContext(io) { accounts.allSignedOut() }

                    override suspend fun estimate(stages: Set<StageId>): Long {
                        val details =
                            if (StageId.Details in stages) withContext(io) { database.detailsDownloadBytes() } else 0L
                        val scope = settings.value.previewScope
                        val previews = if (StageId.Previews in stages) previewEstimates.downloadBytes(scope) else 0L
                        return details + previews
                    }
                },
            basics = platform.basics,
        )

    val lanes: Lanes =
        Lanes(
            pipelineStages,
            laneAsks,
            workPrefs,
            requests,
            ::conditions,
            platform.basics,
        )

    private val phoneDetails =
        MetadataProcessor(
            database,
            kept,
            choices.marks,
            zoneAt,
            clock,
            attempts,
            activity,
            zone,
            storage = localStorage,
            keeps = false,
        )

    private val phoneIndexEffects =
        object : PhoneIndex.Effects {
            // Places and search words in the open app's run; analysis in its own job, app open or not.
            override fun changed(firstRead: Boolean) {
                timeline.showNow()
                derive.catalogChanged()
                onDemand.launch {
                    // The phone's places and search words, local work, run through a pause once it is added.
                    if (firstRead) requests.update { it.lettingThrough(setOf(StageId.Derive), clock.instant()) }
                    laneAsks.askWhileOpen(StageId.Derive)
                }
                // Its job runs every lane, so only when there is something to analyse.
                onDemand.launch { if (analysis.pending() != null) laneAsks.ask(StageId.Analysis) }
            }

            override fun storageFull(cause: StorageFull) {
                storagePause.value = cause
            }
        }

    val phoneIndex =
        PhoneIndex(
            database,
            sources,
            phoneDetails,
            clock,
            activity,
            ownerReads,
            phoneIndexEffects,
        )

    val work: WorkLoop =
        WorkLoop(
            lanes,
            laneAsks,
            platform.work.scheduler,
            {
                sync.opened()
                smartFeatures.downloads.resume()
            },
            sync::leaving,
            platform.basics,
            onDemand,
        )

    val status: Status =
        Status(
            StatusFeed(
                database,
                kept,
                settings.flow,
                laneAsks.status,
                phoneIndex.indexing,
                storagePause.map { it != null },
                platform.basics,
            ),
            timeline,
            accounts,
            health,
            platform.work.phone.map { it.network },
            onDemand,
            platform.basics,
        )

    val diagnostics = Diagnostics(database, settings, syncStore, storage, health, platform.basics)

    private val starting = Mutex()

    // Until set, every start tries again, so one failure is not kept for the process.
    @Volatile private var started = false

    // Under [starting]: a start tried again must not add a second writer.
    private var limiting = false

    /** Gives the original cache its limit and closes what a dead process left open. */
    suspend fun start() {
        if (started) return
        starting.withLock {
            if (started) return
            if (!limiting) {
                // The one writer of the limit; undispatched, so the cache has it before the rest of start.
                onDemand.launch(start = CoroutineStart.UNDISPATCHED) {
                    settings.flow
                        .map { it.originalCacheBytes }
                        .distinctUntilChanged()
                        .collect(originals::limit)
                }
                // A shown "hasn't updated" notice goes when a pause starts; after it, the walks judge again.
                onDemand.launch {
                    settings.flow
                        .map { it.work.downloadsPaused }
                        .distinctUntilChanged()
                        .filter { it }
                        .collect {
                            try {
                                accounts.checkAccess()
                            } catch (e: Exception) {
                                log.error("access not checked", e)
                            }
                        }
                }
                limiting = true
            }
            startNow()
            started = true
        }
    }

    // Safe to run again after it threw: every step is idempotent.
    private suspend fun startNow() {
        withContext(io) {
            sync.control.start()
            recover()
        }
    }

    private suspend fun recover() {
        // A rebuild or a restore leaves the catalog's copy of the user's choices behind.
        choices.syncMirror()
        platform.system.files.legacyIntentSecrets
            .delete()
        onDemand.launch { if (crypt.adoptOlder() or accounts.adoptOlder()) sync.requestSoon() }
        attempts.closeInterrupted()
        platform.work.notices.clearLeftOverWork()
        // So status counts are right before any run.
        Derivations().record(database)
        val exit = ExitLog(database, platform.system.exits, log).record()
        smartFeatures.recover(exit.stoppedByUser, analysis.saved, onDemand)
        smartFeatures.people.start(
            laneAsks,
            platform.basics.elapsed,
            analysis.saved,
            coverLooks,
            onDemand,
            regroupThread,
        )
        onDemand.launch { device.lastExit(exit.device) }
        // Known before it is told: said to have room first, a phone still low would lose its notice for good.
        storagePause.value = localStorage.check()
        onDemand.launch {
            // With no folder nothing waits for the room.
            val folders =
                database.librarySourceQueries
                    .all()
                    .asFlow()
                    .map { it.executeAsList().isNotEmpty() }
            combine(storagePause, folders) { pause, any -> pause != null && any }
                .distinctUntilChanged()
                .collect { platform.work.storage.show(it) }
        }
        onDemand.launch { accounts.checkAccess() }
        onDemand.launch { settings.reconcile() }
    }

    /**
     * Cancels the engine's own jobs, without waiting for them, and closes what it made: loaded models and
     * the threads analysis and regrouping run on. The databases and the platform stay open: their owner closes them.
     */
    override fun close() {
        onDemand.cancel()
        analysis.release()
        runBlocking { photoSearch.release() }
        analysisThread.close()
        regroupThread.close()
    }

    // Local work brings back what archiving cleaned up from an item unarchived.
    suspend fun setMark(assetIds: List<String>, mark: Mark, on: Boolean): ItemsChange =
        withContext(io) { choices.marks.setMark(assetIds, mark, on) }.also {
            sync.requestSoon()
            if (it.unarchived) {
                withContext(io) { requests.update { it.lettingThrough(setOf(StageId.Derive), clock.instant()) } }
                laneAsks.ask(StageId.Derive)
            }
        }

    /** The app is out of sight: what searches keep is given back; the image pass may be waiting for that memory. */
    fun uiHidden() {
        onDemand.launch { photoSearch.release() }
        search.release()
    }

    /** The app is in the background: caches are given back too. */
    fun trimMemory() {
        onDemand.launch { analysis.release() }
        uiHidden()
        derivedStore.dropCaches()
    }

    /** Call when Search opens, so the first query doesn't wait for the text tower to load. */
    fun prepareSearch() {
        onDemand.launch { search.prepare() }
    }

    /** Never deletes anything in Drive; marks and folder choices stay. Blocks: call on IO. */
    fun deleteGone(ids: Set<Long>): GoneDeletion = retention.deleteGone(ids)

    suspend fun syncNow(onMobileData: Boolean): SyncStatus =
        now.withMobileOnce(NowAction.Sync, onMobileData) { sync.syncNow() }

    private fun conditions(): Conditions {
        val low = localStorage.check()
        storagePause.value = low
        val phone = platform.work.phone.value
        return Conditions(
            signedIn = !accounts.allSignedOut(),
            online = phone.online,
            metered = phone.metered,
            power = phone.power,
            storageLow = low != null,
            saver = phone.saver,
            budgetLeft = budget.roomToday(),
            budgetResetsAt = budget.resetsAt(),
        )
    }
}
