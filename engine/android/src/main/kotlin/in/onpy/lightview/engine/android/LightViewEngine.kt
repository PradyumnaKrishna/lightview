// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Uri
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkManager
import `in`.onpy.lightview.engine.android.preview.AndroidPreviewCodec
import `in`.onpy.lightview.engine.android.preview.MediaContentProvider
import `in`.onpy.lightview.engine.android.preview.PlayableOriginal
import `in`.onpy.lightview.engine.android.preview.Playback
import `in`.onpy.lightview.engine.android.preview.SourceDescriptors
import `in`.onpy.lightview.engine.android.source.DocumentTreeSource
import `in`.onpy.lightview.engine.android.source.MissingConfigSource
import `in`.onpy.lightview.engine.android.source.RcloneSource
import `in`.onpy.lightview.engine.android.work.IndexWork
import `in`.onpy.lightview.engine.android.work.PreviewWork
import `in`.onpy.lightview.engine.budget.DownloadBudget
import `in`.onpy.lightview.engine.budget.MeteredMediaSource
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.db.Library_source
import `in`.onpy.lightview.engine.kept.db.KeptDatabase
import `in`.onpy.lightview.engine.metadata.GeoPoint
import `in`.onpy.lightview.engine.metadata.MetadataProcessor
import `in`.onpy.lightview.engine.metadata.ProcessReport
import `in`.onpy.lightview.engine.metadata.StopReason
import `in`.onpy.lightview.engine.places.PlaceProcessor
import `in`.onpy.lightview.engine.preview.MasterReport
import `in`.onpy.lightview.engine.preview.OpenedMaster
import `in`.onpy.lightview.engine.preview.PreviewFiles
import `in`.onpy.lightview.engine.preview.PreviewProcessor
import `in`.onpy.lightview.engine.preview.ThumbnailReport
import `in`.onpy.lightview.engine.scan.ScanReport
import `in`.onpy.lightview.engine.scan.Scanner
import `in`.onpy.lightview.engine.source.MediaKind
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.RcloneConfigCheck
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.user.UserData
import `in`.onpy.lightview.engine.user.db.UserDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.Clock
import java.time.Instant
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
    private val resolver: ContentResolver = context.contentResolver,
    private val grants: UriGrants = ResolverUriGrants(context),
    /** Timestamps only; calendar days follow the device's zone at the time of use. */
    private val clock: Clock = Clock.systemUTC(),
    // Masters are kept, as they cost a download; thumbnails are rebuildable.
    private val files: PreviewFiles =
        PreviewFiles(File(context.noBackupFilesDir, "kept/masters"), File(context.noBackupFilesDir, "thumbs")),
) {
    private val indexLock = Mutex()

    /** The user's choices; its copy in the catalog is brought up to date on creation. */
    private val userData = UserData(user, database, clock).also { it.syncMirror() }
    private val statusFeed = StatusFeed(database, kept, settingsStore, workManager)
    private val descriptors = SourceDescriptors(context.getSystemService(StorageManager::class.java))
    private val previews = PreviewProcessor(database, kept, files, AndroidPreviewCodec(descriptors), clock)
    private val onDemand = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Guards [visibleRequest], which the UI thread and settings changes both replace or cancel. */
    private val visibleLock = Any()
    private var visibleRequest: Job? = null

    /**
     * Mirrors the setting, which the notifications' Pause action writes without the
     * engine; running passes check it before each file.
     */
    @Volatile private var downloadsPaused = false

    init {
        onDemand.launch {
            settingsStore.settings.collect { settings ->
                downloadsPaused = settings.downloadsPaused
                if (settings.downloadsPaused) synchronized(visibleLock) { visibleRequest?.cancel() }
            }
        }
    }

    /** Read-only views of the catalog for browsing. */
    val timeline = Timeline(database, files)

    /** The user's marks and albums, and their export and import. */
    val choices = Choices(database, userData, resolver, clock)

    /** The imported rclone config, for folders read without RSAF. */
    private val rclone = Rclone(RcloneConfigStore(File(context.noBackupFilesDir, "rclone.conf.enc")))

    /** Reads the bundled place table (about 15 MB in memory); each index pass loads it at most once. */
    private fun loadPlaces() = context.bundledPlaces()

    internal val playback =
        Playback(descriptors, locate = { assetId ->
            database.previewQueries.contentOf(assetId).executeAsOneOrNull()?.let { content ->
                PlayableOriginal(content.size, content.motion_video_length) {
                    meteredSource(content.source_id, recordingOnly()).open(content.locator)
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
                is RcloneConfigCheck.Result.Valid -> RcloneImportResult.Imported(result.remotes)
                is RcloneConfigCheck.Result.Invalid -> RcloneImportResult.Invalid(result.reason)
            }
        }

    /** The usable remotes of the imported rclone config; empty when there is none. */
    suspend fun rcloneRemotes(): List<String> = withContext(Dispatchers.IO) { rclone.remotes() }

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
                when (val walk = RcloneSource(root).probe()) {
                    null -> Unit
                    else -> return@withContext AddFolderResult.FolderUnreadable(walk)
                }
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

    /**
     * Starts an index pass now unless one is already queued or running. Asking for one
     * is asking for downloads, so it also resumes them when they are paused.
     */
    suspend fun indexNow() {
        if (settingsStore.current().downloadsPaused) {
            setDownloadsPaused(false)
        } else {
            IndexWork.runNow(workManager, settingsStore.current())
        }
    }

    /** Queues another pass to continue metadata work left by the current one, unless paused. */
    suspend fun continueIndexing() {
        val settings = settingsStore.current()
        if (!settings.downloadsPaused) IndexWork.continueLater(workManager, settings)
    }

    /** Whether the user paused background downloads; read from the store, so current even at startup. */
    suspend fun downloadsPaused(): Boolean = settingsStore.current().downloadsPaused

    /** Ensures the daily pass is scheduled without moving an existing schedule. */
    suspend fun ensureScheduled() =
        IndexWork.scheduleDaily(workManager, settingsStore.current(), ExistingPeriodicWorkPolicy.KEEP)

    /** Sets the daily download budget and reschedules the daily pass. */
    suspend fun setDailyBudget(bytes: Long): SetBudgetResult {
        if (bytes <= 0) return SetBudgetResult.InvalidBudget
        // Passes check the budget before every item, so queued work needs no change.
        settingsStore.update { it.copy(dailyBudgetBytes = bytes) }
        return SetBudgetResult.Updated
    }

    /** Restricts daily and on-demand indexing to unmetered networks, or lifts it. */
    suspend fun setWifiOnly(wifiOnly: Boolean) = changeConstraints { it.copy(wifiOnly = wifiOnly) }

    /** Downloads masters in the background only while charging, or at any time. */
    suspend fun setMastersWhileChargingOnly(chargingOnly: Boolean) =
        changeConstraints { it.copy(mastersWhileChargingOnly = chargingOnly) }

    /** Turns the app lock on or off; the app enforces it with the device credential. */
    suspend fun setAppLock(enabled: Boolean) {
        settingsStore.update { it.copy(appLock = enabled) }
    }

    /**
     * Pauses background downloads, metadata and master previews alike, or resumes them.
     * Running passes finish the files in progress, then stop; opening an item still
     * reads it while paused. Resuming starts an index pass, which continues metadata,
     * and a preview pass if masters are waiting.
     */
    suspend fun setDownloadsPaused(paused: Boolean) {
        val settings = settingsStore.update { it.copy(downloadsPaused = paused) }
        if (paused) {
            downloadsPaused = true
            synchronized(visibleLock) { visibleRequest?.cancel() }
            PreviewWork.cancel(workManager)
        } else {
            downloadsPaused = false
            IndexWork.runNow(workManager, settings)
            withContext(Dispatchers.IO) { enqueuePreviewsIfPending(settings, ExistingWorkPolicy.KEEP) }
        }
    }

    /**
     * Applies new constraints to our work: the daily pass and every pass not started
     * yet. A running preview pass is replaced only when the rules got stricter (it may
     * be downloading on a network or battery the user just excluded); otherwise it
     * finishes, and its follow-up is queued with the new constraints.
     */
    private suspend fun changeConstraints(transform: (EngineSettings) -> EngineSettings) {
        val before = settingsStore.current()
        val after = settingsStore.update(transform)
        val stricter =
            (after.wifiOnly && !before.wifiOnly) || (after.mastersWhileChargingOnly && !before.mastersWhileChargingOnly)
        IndexWork.scheduleDaily(workManager, after, ExistingPeriodicWorkPolicy.UPDATE)
        withContext(Dispatchers.IO) {
            IndexWork.updateWaiting(workManager, after)
            if (stricter || !PreviewWork.isRunning(workManager)) {
                enqueuePreviewsIfPending(after, ExistingWorkPolicy.REPLACE)
            }
        }
    }

    /** Call on an IO thread: it queries the catalog. */
    private fun enqueuePreviewsIfPending(settings: EngineSettings, policy: ExistingWorkPolicy) {
        if (database.previewQueries.anyPendingMaster().executeAsOne()) {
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
        withContext(Dispatchers.IO) {
            val budget = budget(settingsStore.current().dailyBudgetBytes)
            // Totals of folders already finished; the current folder reports its own as it goes.
            var kept = 0
            var bytes = 0L
            val reports =
                database.librarySourceQueries.all().executeAsList().map { source ->
                    val reading = MeteredMediaSource(sourceAt(source.kind, source.root), budget)
                    previews
                        .fetchMasters(
                            source.id,
                            reading,
                            budget,
                            shouldContinue = { clock.instant() < deadline && !downloadsPaused },
                            onProgress = { onProgress(kept + it.kept, bytes + it.bytesRead) },
                        ).also {
                            kept += it.kept
                            bytes += it.bytesRead
                        }
                }
            PreviewPassResult(reports)
        }

    /**
     * Tells the engine which items are on screen. Items still visible half a second
     * later get their masters first, within the daily budget and the Wi-Fi-only
     * setting but regardless of charging; a newer call replaces the request.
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
                        val settings = settingsStore.current()
                        if (settings.downloadsPaused) return@launch
                        if (settings.wifiOnly && isMeteredNetwork()) return@launch
                        val budget = budget(settings.dailyBudgetBytes)
                        // A pause stops the fetch before its next item.
                        previews.fetchMastersFor(assetIds, { meteredSource(it, budget) }, budget) { !downloadsPaused }
                    }
                }
        }

    /**
     * Opens an item in the viewer. A photo without a master is read now: a user read,
     * counted but never blocked by the budget, which keeps the master for next time.
     * Videos and motion clips stream through [MediaContentProvider] when played.
     */
    suspend fun open(assetId: String): OpenResult =
        withContext(Dispatchers.IO) {
            val content =
                database.previewQueries.contentOf(assetId).executeAsOneOrNull()
                    ?: return@withContext OpenResult.Gone
            if (MediaKind.fromDb(content.kind) == MediaKind.Video) {
                val poster = kept.keptQueries.masterFor(content.content_key).executeAsOneOrNull()
                return@withContext OpenResult.Video(
                    uri = MediaContentProvider.assetUri(context, assetId).toString(),
                    posterPath =
                        files.master(content.content_key).takeIf { poster?.failure == null && it.isFile }?.path,
                )
            }
            when (val master = previews.openMaster(assetId) { meteredSource(it, recordingOnly()) }) {
                is OpenedMaster.Ready -> {
                    OpenResult.Photo(
                        masterPath = master.file.path,
                        width = master.width,
                        height = master.height,
                        motionClipUri =
                            content.motion_video_length?.let {
                                MediaContentProvider.motionUri(context, assetId).toString()
                            },
                    )
                }

                is OpenedMaster.Undecodable -> {
                    OpenResult.Undecodable(master.reason)
                }

                is OpenedMaster.SourceFailed -> {
                    OpenResult.Unavailable(master.error)
                }

                OpenedMaster.Gone -> {
                    OpenResult.Gone
                }
            }
        }

    /** Library folder [sourceId] as a source whose reads are recorded in [budget]. */
    private fun meteredSource(sourceId: Long, budget: DownloadBudget): MediaSource {
        val source = database.librarySourceQueries.byId(sourceId).executeAsOne()
        return MeteredMediaSource(sourceAt(source.kind, source.root), budget)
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

    /** For user reads: counted in today's usage, never checked against the limit. */
    private fun recordingOnly() = budget(Long.MAX_VALUE)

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
     * One index pass, called by the index worker: scans every library folder, then
     * reads metadata for new and changed files within today's download budget, then
     * names places and derives thumbnails locally.
     *
     * A folder whose grant was revoked or whose listing fails is recorded as such in
     * its scan run; the other folders are still processed. Metadata work stops at
     * [deadline] so the pass ends inside WorkManager's execution window.
     *
     * @param listFolders false for a follow-up pass, which works on the listing the
     *   pass before it made; new and changed files wait for the next full pass.
     * @return what happened; [IndexResult.moreWork] means the deadline cut metadata
     *   processing short and another pass should follow.
     */
    suspend fun indexAll(deadline: Instant = Instant.MAX, listFolders: Boolean = true): IndexResult =
        indexLock.withLock {
            withContext(Dispatchers.IO) {
                val scanner = Scanner(database, clock)
                val scans =
                    if (!listFolders) {
                        emptyList()
                    } else {
                        database.librarySourceQueries.all().executeAsList().mapNotNull { source ->
                            if (!stillPresent(source.id)) return@mapNotNull null
                            scanner.scan(source.id, sourceAt(source.kind, source.root))
                        }
                    }

                val budget = budget(settingsStore.current().dailyBudgetBytes)
                // Time zones and place names share one table, loaded only if a file needs it.
                val places = lazy(::loadPlaces)
                val zoneAt = { p: GeoPoint -> places.value.zoneAt(p.latitude, p.longitude) }
                val processor = MetadataProcessor(database, kept, userData, zoneAt, clock, ZoneId.systemDefault())
                val metadata =
                    database.librarySourceQueries.all().executeAsList().map { source ->
                        val reading = MeteredMediaSource(sourceAt(source.kind, source.root), budget)
                        processor.process(source.id, reading, budget) { clock.instant() < deadline && !downloadsPaused }
                    }
                // Local work only: place names from kept positions, and thumbnails from
                // kept masters and embedded previews.
                PlaceProcessor(database, loadPlaces = { places.value }).process { clock.instant() < deadline }
                val thumbnails =
                    database.librarySourceQueries.all().executeAsList().map { source ->
                        previews.deriveThumbnails(source.id) { clock.instant() < deadline }
                    }
                enqueuePreviewsIfPending(settingsStore.current(), ExistingWorkPolicy.KEEP)
                IndexResult(scans, metadata, thumbnails)
            }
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

/** Outcome of one [LightViewEngine.indexAll] pass, per library folder. */
data class IndexResult(
    val scans: List<ScanReport>,
    val metadata: List<ProcessReport>,
    val thumbnails: List<ThumbnailReport>,
) {
    val moreWork: Boolean get() = metadata.any { it.stop == StopReason.TimeUp } || thumbnails.any { !it.finished }

    /** A folder could not be listed or read for a reason that may pass; see [mayPassOnItsOwn]. */
    val sourceFailed: Boolean
        get() = scans.any { it.cause?.mayPassOnItsOwn == true } || metadata.any { it.stop.isPassingSourceFailure }
}

/** Outcome of one [LightViewEngine.fetchMasters] pass, per library folder. */
data class PreviewPassResult(val reports: List<MasterReport>) {
    val moreWork: Boolean get() = reports.any { it.stop == StopReason.TimeUp }

    /** A folder's originals could not be read for a reason that may pass; see [mayPassOnItsOwn]. */
    val sourceFailed: Boolean get() = reports.any { it.stop.isPassingSourceFailure }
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

/** Outcome of [LightViewEngine.open]. */
sealed interface OpenResult {
    /** A photo's master. [motionClipUri] plays the video inside a motion photo. */
    data class Photo(val masterPath: String, val width: Int, val height: Int, val motionClipUri: String?) : OpenResult

    /** A video, played from [uri]; [posterPath] is its master frame once fetched. */
    data class Video(val uri: String, val posterPath: String?) : OpenResult

    /** This device cannot decode the original. */
    data class Undecodable(val reason: String) : OpenResult

    /** The original could not be read (offline, revoked, deleted since listed). */
    data class Unavailable(val error: SourceError) : OpenResult

    /** The item is no longer in the library. */
    data object Gone : OpenResult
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
    /** Kept; [remotes] are the usable crypt remotes to add folders from. */
    data class Imported(val remotes: List<String>) : RcloneImportResult

    /** Not usable; [reason] says why and what to do. */
    data class Invalid(val reason: String) : RcloneImportResult

    data class Unreadable(val reason: String) : RcloneImportResult
}

/** Outcome of [LightViewEngine.removeFolder]. */
sealed interface RemoveFolderResult {
    data object Removed : RemoveFolderResult

    data object NotFound : RemoveFolderResult
}

/** Outcome of [LightViewEngine.setDailyBudget]. */
enum class SetBudgetResult { Updated, InvalidBudget }
