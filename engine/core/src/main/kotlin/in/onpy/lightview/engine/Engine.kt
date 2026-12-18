// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine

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
import `in`.onpy.lightview.engine.browse.search.SearchAnswer
import `in`.onpy.lightview.engine.browse.search.SearchIndex
import `in`.onpy.lightview.engine.browse.search.SearchRequest
import `in`.onpy.lightview.engine.browse.search.Suggestion
import `in`.onpy.lightview.engine.browse.timeline.FaceInItem
import `in`.onpy.lightview.engine.browse.timeline.Library
import `in`.onpy.lightview.engine.browse.timeline.TimelineItem
import `in`.onpy.lightview.engine.common.Today
import `in`.onpy.lightview.engine.data.choices.Choices
import `in`.onpy.lightview.engine.data.choices.ItemsChange
import `in`.onpy.lightview.engine.data.choices.Mark
import `in`.onpy.lightview.engine.data.db.Databases
import `in`.onpy.lightview.engine.data.db.IN_CHUNK
import `in`.onpy.lightview.engine.data.db.LocalStorage
import `in`.onpy.lightview.engine.data.db.StorageFull
import `in`.onpy.lightview.engine.library.LibraryWork
import `in`.onpy.lightview.engine.library.connections.Account
import `in`.onpy.lightview.engine.library.connections.FolderCrypt
import `in`.onpy.lightview.engine.library.connections.Sources
import `in`.onpy.lightview.engine.library.details.DetailsStage
import `in`.onpy.lightview.engine.library.details.MetadataProcessor
import `in`.onpy.lightview.engine.library.details.PlaceProcessor
import `in`.onpy.lightview.engine.library.details.detailsDownloadBytes
import `in`.onpy.lightview.engine.library.folders.Folders
import `in`.onpy.lightview.engine.library.folders.LibrarySourceRows
import `in`.onpy.lightview.engine.library.previews.KeptMasters
import `in`.onpy.lightview.engine.library.previews.MasterReader
import `in`.onpy.lightview.engine.library.previews.Masters
import `in`.onpy.lightview.engine.library.previews.PreviewEstimate
import `in`.onpy.lightview.engine.library.previews.PreviewEstimates
import `in`.onpy.lightview.engine.library.previews.PreviewsStage
import `in`.onpy.lightview.engine.library.previews.Thumbnails
import `in`.onpy.lightview.engine.library.scan.Feed
import `in`.onpy.lightview.engine.library.scan.PhoneIndex
import `in`.onpy.lightview.engine.library.scan.Scanner
import `in`.onpy.lightview.engine.library.scan.Sweep
import `in`.onpy.lightview.engine.library.scan.WalkStage
import `in`.onpy.lightview.engine.library.tidy.ArchivedPreviews
import `in`.onpy.lightview.engine.library.tidy.DeriveStage
import `in`.onpy.lightview.engine.library.tidy.GoneDeletion
import `in`.onpy.lightview.engine.library.tidy.Repairs
import `in`.onpy.lightview.engine.library.tidy.Retention
import `in`.onpy.lightview.engine.library.tidy.TidyStage
import `in`.onpy.lightview.engine.media.places.PlaceTable
import `in`.onpy.lightview.engine.media.tags.GeoPoint
import `in`.onpy.lightview.engine.smart.SmartFeaturesOnPhone
import `in`.onpy.lightview.engine.smart.analysis.Device
import `in`.onpy.lightview.engine.smart.derived.DerivedStore
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.PhoneItem
import `in`.onpy.lightview.engine.source.TrashMove
import `in`.onpy.lightview.engine.source.budget.DownloadBudget
import `in`.onpy.lightview.engine.source.budget.MeteredMediaSource
import `in`.onpy.lightview.engine.system.diagnostics.ExitLog
import `in`.onpy.lightview.engine.system.health.CheckKind
import `in`.onpy.lightview.engine.system.health.Health
import `in`.onpy.lightview.engine.system.health.Issues
import `in`.onpy.lightview.engine.system.settings.EngineSettings
import `in`.onpy.lightview.engine.system.settings.PhoneStorage
import `in`.onpy.lightview.engine.system.settings.Settings
import `in`.onpy.lightview.engine.system.settings.StorageUse
import `in`.onpy.lightview.engine.system.settings.WorkSettingsEffects
import `in`.onpy.lightview.engine.system.status.EngineStatus
import `in`.onpy.lightview.engine.system.status.EngineStatusFlows
import `in`.onpy.lightview.engine.system.status.FolderStatus
import `in`.onpy.lightview.engine.system.status.LibraryStatus
import `in`.onpy.lightview.engine.system.status.StatusFeed
import `in`.onpy.lightview.engine.work.Activity
import `in`.onpy.lightview.engine.work.Conditions
import `in`.onpy.lightview.engine.work.Derivations
import `in`.onpy.lightview.engine.work.LaneAsks
import `in`.onpy.lightview.engine.work.Lanes
import `in`.onpy.lightview.engine.work.MobileData
import `in`.onpy.lightview.engine.work.NowAction
import `in`.onpy.lightview.engine.work.NowActions
import `in`.onpy.lightview.engine.work.OwnerReadGate
import `in`.onpy.lightview.engine.work.PipelineRequests
import `in`.onpy.lightview.engine.work.Rules
import `in`.onpy.lightview.engine.work.StageId
import `in`.onpy.lightview.engine.work.StageRunner
import `in`.onpy.lightview.engine.work.Start
import `in`.onpy.lightview.engine.work.WorkAttempts
import `in`.onpy.lightview.engine.work.WorkLoop
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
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

    val settings: Settings =
        Settings(
            platform.system.prefs,
            today,
            log,
            WorkSettingsEffects(
                schedule = platform.work.scheduler,
                work = laneAsks,
                basics = platform.basics,
            ),
        )

    private val budget = DownloadBudget(database, { settings.value.dailyLimit.bytes }, today)

    val files = platform.system.files.previews

    private val derivedStore = DerivedStore(databases.derived, database, clock, log)

    private val choices = Choices(databases.user, database, clock, folderRows = LibrarySourceRows(database))

    private val storagePause = MutableStateFlow<StorageFull?>(null)

    private val attempts = WorkAttempts(database, clock)

    private val storage = LocalStorage(platform.system.freeSpace)

    /** Reads the user waits for, which background work yields to before each next file. */
    val ownerReads = OwnerReadGate()

    private val originals = platform.system.originals

    private val thumbnails = Thumbnails(database, kept, files, platform.media.previewCodec, storage)

    private val keptMasters = KeptMasters(database, kept, files, thumbnails, attempts, clock)

    val previews =
        Masters(
            database,
            keptMasters,
            MasterReader(platform.media.previewCodec),
            StageRunner(attempts, activity, storage, Masters.PARALLEL, io),
            activity,
            clock,
        )

    private val phoneStorage = PhoneStorage(platform.system.files.root, originals)

    private val backupKeys = BackupKeys(platform.backup.key, platform.backup.passphrase)

    private val backupWriter = BackupWriter(database, kept, choices, files, clock)

    private val backupMerger = BackupMerger(database, kept, choices, files, clock)

    private val requests = PipelineRequests(platform.system.files.pipelineRequests)

    val syncStore = SyncStore(databases.user)

    private val device =
        Device(
            platform.system.files.xnnpack,
            platform.smart.phoneLoad,
            platform.system.build.versionCode,
            platform.system.build.fingerprint,
            platform.smart.capable,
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
            syncBackup = { settings.value.syncBackup },
            previewsSince = settings::previewsSince,
            log = log,
        )

    val backup = BackupFile(backupKeys, backupWriter, backupMerger, sync.devices::keyChanged, sync.devices::keyShown)

    val smartFeatures: SmartFeaturesOnPhone =
        SmartFeaturesOnPhone(
            database,
            derivedStore,
            choices.people,
            choices.people.changeCount,
            platform.system.files,
            files,
            platform.smart.faceImages,
            config.models,
            platform.smart.runtimes.open(device),
            platform.smart.pixels,
            platform.smart.phoneOriginals,
            device,
            platform.smart.capable,
            platform.system.freeSpace,
            attempts,
            activity,
            clock,
            platform.basics.elapsed,
            licencesAccepted = { settings.value.licencesAccepted },
            recordLicence = { id -> settings.update { it.copy(licencesAccepted = it.licencesAccepted + id) } },
            peopleMode = { settings.value.peopleMode },
            setPeopleMode = { mode -> settings.update { it.copy(peopleMode = mode) } },
            work = laneAsks,
            peopleChanged = sync::requestSoon,
            online = { platform.work.phone.map { it.online } },
            platform.smart.jobs,
            scope = onDemand,
            log = log,
        )

    private val searchIndex = SearchIndex(database, smartFeatures.people.moves)

    val library: Library = Library(database, files, smartFeatures.people.moves, searchIndex)

    private val places = PlaceTable(platform.media.places)

    private val zoneAt: (GeoPoint) -> ZoneId? = { places().zoneAt(it.latitude, it.longitude) }

    private val finder = Search(searchIndex, smartFeatures.search, clock, loadPlaces = places)

    val issues =
        Issues(database, kept, choices.problems, files, attempts.maxAttempts, keptMasters::retryMasters) {
            withContext(io) { workAgain() }
        }

    private val retention =
        Retention(database, kept, files, choices.folders, choices.problems, derivedStore::forget, clock)

    private val archived = ArchivedPreviews(database, kept, files, choices.marks, clock)

    val repairs = Repairs(database, kept, keptMasters, derivedStore::forget, laneAsks)

    val health =
        Health(
            database,
            issues,
            phone = platform.system.facts,
            budgetSpent = { budget.roomToday() == 0L },
            storagePaused = { storagePause.value },
            ignored = { settings.value.ignoredHealth },
            clock = clock,
        )

    private val crypt =
        FolderCrypt(choices.folders, platform.library.cryptConfig, auth, config.driveApi, changed = sync::requestSoon)

    private val sources =
        Sources(database, crypt, auth, config.driveApi, platform.library.phoneMedia, config.sources)

    private val sweep = Sweep(database, clock)

    val folders =
        Folders(database, choices.folders, sources, crypt, sweep, changed = sync::requestSoon, walkNow = {
            nowActions.walkNow()
        })

    val account: Account = Account(auth, platform.library.access, database, clock, walkNow = { nowActions.walkNow() })

    private val libraryWork =
        LibraryWork(database, sources, ownerReads, budget, clock, settings::previewsSince) { storagePause.value = it }

    private val placeProcessor = PlaceProcessor(database, places)

    private val derive =
        DeriveStage(libraryWork, placeProcessor, archived, thumbnails, database, clock, searchIndex::refreshDocs)

    private val tidy = TidyStage(retention, archived, kept, clock)

    private val walkScanner = Scanner(database, clock, activity = activity, io = io)

    private val walk =
        WalkStage(libraryWork, walkScanner, Feed(database, clock, io), requests, laneAsks, clock) { changed ->
            if (changed) derive.catalogChanged()
            tidy.walked()
            account.checkAccess()
        }

    private val remoteDetails =
        MetadataProcessor(database, kept, choices.marks, zoneAt, clock, attempts, activity, zone, storage = storage)

    private val details = DetailsStage(libraryWork, remoteDetails, sync.others, account, derive::catalogChanged)

    private val pipelineStages =
        sync.stages +
            listOf(walk, details, derive, PreviewsStage(libraryWork, previews, requests), smartFeatures.stage, tidy)

    private val previewEstimates = PreviewEstimates(database, kept, today, io)

    private val nowActions =
        NowActions(
            pipelineStages,
            requests,
            laneAsks,
            platform.work.scheduler,
            platform.work.phone,
            settings = { settings.value },
            resume = settings::resume,
            budget = budget,
            estimate = {
                withContext(io) { database.detailsDownloadBytes() } + previewEstimates.downloadBytes(it.previewScope)
            },
            signedOut = { withContext(io) { account.needsSignIn() } },
            basics = platform.basics,
        )

    val lanes: Lanes =
        Lanes(
            pipelineStages,
            laneAsks,
            rules = { rules(settings.value) },
            conditions = ::conditions,
            clock = clock,
            failed = { stage, e -> log.error("stage $stage failed", e) },
            intents = sync::intentStates,
            looked = nowActions::endGrant,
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
            storage = storage,
            keeps = false,
        )

    val phoneIndex =
        PhoneIndex(
            database,
            sources,
            phoneDetails,
            clock,
            activity,
            // Places and search words in the open app's run; analysis in its own job, app open or not.
            changed = {
                derive.catalogChanged()
                laneAsks.askWhileOpen(StageId.Derive)
                // Its job runs every lane, so only when there is something to analyse.
                onDemand.launch { if (smartFeatures.stage.pending() != null) laneAsks.ask(StageId.Analysis) }
            },
            storageFull = { storagePause.value = it },
        )

    private val statusFeed =
        StatusFeed(
            database,
            kept,
            settings.flow,
            platform.work.scheduler.nextPeriodicRun(),
            laneAsks.status,
            phoneIndex.indexing,
            settings::previewsSince,
            storagePause.map { it != null },
            platform.basics,
        )

    val work: WorkLoop =
        WorkLoop(
            lanes,
            laneAsks,
            platform.work.scheduler,
            { rules(settings.value) },
            platform.basics,
            onDemand,
        )

    private val statusFlows =
        EngineStatusFlows(
            statusFeed.flow(),
            library,
            auth.account,
            health,
            platform.work.phone.map { it.network },
            onDemand,
            clock,
        )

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
        // Checks for crypt folders kept before the library held them, for other devices' configs.
        onDemand.launch { crypt.recordChecks() }
        attempts.closeInterrupted()
        platform.work.notices.clearLeftOverWork()
        // So status counts are right before any run.
        Derivations().record(database)
        val exit = ExitLog(database, platform.system.exits, log).record()
        smartFeatures.recover(exit.stoppedByUser)
        onDemand.launch { device.lastExit(exit.device) }
        onDemand.launch { account.checkAccess() }
        onDemand.launch { settings.reconcile() }
    }

    /**
     * Cancels the engine's own jobs, without waiting for them, and closes what it made: loaded models and
     * the threads they run on. The databases and the platform stay open: their owner closes them.
     */
    override fun close() {
        onDemand.cancel()
        smartFeatures.close()
    }

    // Local work brings back what archiving cleaned up from an item unarchived.
    suspend fun setMark(assetIds: List<String>, mark: Mark, on: Boolean): ItemsChange =
        withContext(io) { choices.marks.setMark(assetIds, mark, on) }.also {
            sync.requestSoon()
            if (it.unarchived) laneAsks.ask(StageId.Derive)
        }

    /**
     * Words fill clauses with the names they read, and the rest match names and, once Photo search
     * is ready, what is in a photo. A result's items are read with [Library.itemsOf].
     */
    suspend fun search(request: SearchRequest): SearchAnswer = finder.search(request)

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

    private fun workAgain() {
        laneAsks.ask(StageId.Details)
        laneAsks.ask(StageId.Derive)
        laneAsks.ask(StageId.Previews)
        laneAsks.ask(StageId.Analysis)
    }

    /** Never deletes anything in Drive; marks and folder choices stay. Blocks: call on IO. */
    fun deleteGone(ids: Set<Long>): GoneDeletion = retention.deleteGone(ids)

    suspend fun ignoreCheck(kind: CheckKind, ignored: Boolean) {
        settings.update { it.copy(ignoredHealth = if (ignored) it.ignoredHealth + kind else it.ignoredHealth - kind) }
    }

    suspend fun libraryFolders(): List<FolderStatus> = withContext(io) { statusFeed.folders() }

    /** The tile of a phone item, in Android's trash too, as JPEG; null for anything else or when there is none. */
    suspend fun phoneThumbnail(assetId: String, side: Int): ByteArray? =
        withContext(io) {
            database.sourceObjectQueries.phoneTileOf(assetId).executeAsOneOrNull()?.let {
                platform.library.phoneMedia.thumbnail(
                    it.locator.toLong(),
                    side,
                    it.orientation?.toInt(),
                    frontCamera = it.lens?.contains("front", ignoreCase = true) == true,
                )
            }
        }

    /**
     * Moves the phone's own among [assetIds] into the platform's trash or back out, once the user says yes
     * to its dialog ([confirm], given the files); the others are left alone. The catalog follows at once.
     *
     * @return how many moved; 0 when the user said no.
     */
    suspend fun trash(assetIds: List<String>, move: TrashMove, confirm: suspend (List<PhoneItem>) -> Boolean): Int {
        val phoneFiles =
            withContext(io) {
                assetIds.chunked(IN_CHUNK).flatMap { database.sourceObjectQueries.phoneFilesOf(it).executeAsList() }
            }
        if (phoneFiles.isEmpty() || !confirm(phoneFiles.map { PhoneItem(it.locator.toLong(), it.kind) })) return 0
        withContext(io) { sweep.trashed(phoneFiles.map { it.id }, move) }
        return phoneFiles.size
    }

    /** The phone's items in the platform's trash, newest first; empty when access is gone. */
    suspend fun trashed(): List<TimelineItem> =
        withContext(io) {
            library.trashed(
                platform.library.phoneMedia
                    .trashedIds()
                    .map(Long::toString),
            )
        }

    suspend fun indexNow(onMobileData: Boolean): Start = nowActions.indexNow(onMobileData)

    suspend fun readDetailsNow(onMobileData: Boolean): Start = nowActions.readDetailsNow(onMobileData)

    suspend fun downloadPreviewsNow(onMobileData: Boolean): Start = nowActions.downloadPreviewsNow(onMobileData)

    suspend fun syncNow(onMobileData: Boolean): SyncStatus =
        nowActions.withMobileOnce(NowAction.Sync, onMobileData) { sync.syncNow() }

    suspend fun mobileConsentNeeded(action: NowAction): Set<MobileData> = nowActions.mobileConsentNeeded(action)

    suspend fun previewEstimates(): List<PreviewEstimate> = previewEstimates.all(settings.value.dailyLimit.bytes)

    suspend fun storage(): StorageUse = phoneStorage.use()

    suspend fun clearOriginalCache(): Long = phoneStorage.clearOriginalCache()

    // Counted, never limited; background reads reserve their bytes instead.
    fun ownerSource(sourceId: Long): MediaSource = MeteredMediaSource(sources.of(sourceId), budget)

    fun status(): Flow<EngineStatus> = statusFlows.status

    fun libraryStatus(): Flow<LibraryStatus> = statusFlows.libraryStatus()

    /** The app is in sight: what may have changed while it was away is looked at again. */
    fun opened() {
        sync.opened()
        smartFeatures.downloads.resume()
    }

    suspend fun whileOpen() = work.whileOpen(platform.work.phone)

    // Call on IO.
    private fun rules(settings: EngineSettings): Rules = Rules.of(settings, requests.get(), clock.instant())

    private fun conditions(): Conditions {
        val low = storage.check()
        storagePause.value = low
        val phone = platform.work.phone.value
        return Conditions(
            signedIn = !account.needsSignIn(),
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
