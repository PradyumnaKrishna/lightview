// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.ApplicationInfo
import android.os.storage.StorageManager
import android.util.Log
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import `in`.onpy.lightview.engine.Engine
import `in`.onpy.lightview.engine.EngineConfig
import `in`.onpy.lightview.engine.Platform
import `in`.onpy.lightview.engine.android.auth.google.DriveAccess
import `in`.onpy.lightview.engine.android.auth.google.DriveAuth
import `in`.onpy.lightview.engine.android.auth.google.FakeDriveAccess
import `in`.onpy.lightview.engine.android.auth.google.SignedOut
import `in`.onpy.lightview.engine.android.backup.Backups
import `in`.onpy.lightview.engine.android.backup.androidBackup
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
import `in`.onpy.lightview.engine.android.phone.PhoneAccess
import `in`.onpy.lightview.engine.android.phone.PhoneMediaStore
import `in`.onpy.lightview.engine.android.phone.PhoneWatch
import `in`.onpy.lightview.engine.android.platform.AndroidBuild
import `in`.onpy.lightview.engine.android.platform.EngineDatabases
import `in`.onpy.lightview.engine.android.platform.EngineLog
import `in`.onpy.lightview.engine.android.platform.KeystoreSecrets
import `in`.onpy.lightview.engine.android.platform.PhoneSignals
import `in`.onpy.lightview.engine.android.platform.SettingsStore
import `in`.onpy.lightview.engine.android.platform.androidBasics
import `in`.onpy.lightview.engine.android.platform.androidSystem
import `in`.onpy.lightview.engine.android.platform.bundledPlaces
import `in`.onpy.lightview.engine.android.smart.SmartOverrides
import `in`.onpy.lightview.engine.android.smart.androidSmart
import `in`.onpy.lightview.engine.android.work.ProcessPresence
import `in`.onpy.lightview.engine.android.work.Schedule
import `in`.onpy.lightview.engine.android.work.WorkNotification
import `in`.onpy.lightview.engine.backup.sync.LibrarySync
import `in`.onpy.lightview.engine.backup.sync.SyncStatus
import `in`.onpy.lightview.engine.backup.sync.space.DriveSpace
import `in`.onpy.lightview.engine.browse.search.PhotoStatus
import `in`.onpy.lightview.engine.browse.search.SearchAnswer
import `in`.onpy.lightview.engine.browse.search.SearchRequest
import `in`.onpy.lightview.engine.browse.search.Suggestion
import `in`.onpy.lightview.engine.browse.timeline.FaceInItem
import `in`.onpy.lightview.engine.browse.timeline.Library
import `in`.onpy.lightview.engine.browse.timeline.TimelineItem
import `in`.onpy.lightview.engine.common.START_GRACE
import `in`.onpy.lightview.engine.data.choices.ItemsChange
import `in`.onpy.lightview.engine.data.choices.Mark
import `in`.onpy.lightview.engine.data.db.Databases
import `in`.onpy.lightview.engine.library.LibraryPorts
import `in`.onpy.lightview.engine.library.connections.SignInResult
import `in`.onpy.lightview.engine.library.folders.AddFolderResult
import `in`.onpy.lightview.engine.library.folders.Encryption
import `in`.onpy.lightview.engine.library.folders.Folders
import `in`.onpy.lightview.engine.library.folders.RemoveFolderResult
import `in`.onpy.lightview.engine.library.folders.ShowFolderResult
import `in`.onpy.lightview.engine.library.tidy.GoneDeletion
import `in`.onpy.lightview.engine.library.tidy.Maintenance
import `in`.onpy.lightview.engine.library.tidy.RepairKind
import `in`.onpy.lightview.engine.media.MediaPorts
import `in`.onpy.lightview.engine.smart.SmartFeaturesOnPhone
import `in`.onpy.lightview.engine.source.ReadPattern
import `in`.onpy.lightview.engine.source.TrashMove
import `in`.onpy.lightview.engine.system.diagnostics.LogFile
import `in`.onpy.lightview.engine.system.health.CheckKind
import `in`.onpy.lightview.engine.system.health.Health
import `in`.onpy.lightview.engine.system.health.Issues
import `in`.onpy.lightview.engine.system.settings.EngineSettings
import `in`.onpy.lightview.engine.system.settings.PreviewEstimate
import `in`.onpy.lightview.engine.system.settings.StorageUse
import `in`.onpy.lightview.engine.system.status.EngineStatus
import `in`.onpy.lightview.engine.system.status.FolderStatus
import `in`.onpy.lightview.engine.system.status.LibraryStatus
import `in`.onpy.lightview.engine.work.Activity
import `in`.onpy.lightview.engine.work.Lanes
import `in`.onpy.lightview.engine.work.MobileData
import `in`.onpy.lightview.engine.work.NowAction
import `in`.onpy.lightview.engine.work.Start
import `in`.onpy.lightview.engine.work.WorkLoop
import `in`.onpy.lightview.engine.work.WorkPorts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Clock

/**
 * One instance per process, owned by the app's `Application` ([EngineHost]): it gives the [Engine] Android
 * as its platform and follows the app's lifecycle. The phone's own photos are indexed whenever Android's
 * media store changes ([PhoneWatch]).
 *
 * @example
 *   val engine = LightViewEngine.create(context, appScope) // off the main thread: opens databases
 *   engine.addDriveFolder(folderId, name, Encryption.RcloneCrypt) // listed once, then indexed
 *   engine.status().collect { render(it) }
 */
class LightViewEngine internal constructor(
    private val context: Context,
    databases: Databases,
    settingsStore: SettingsStore,
    schedule: Schedule,
    val drive: DriveAccess = SignedOut,
    config: EngineConfig = EngineConfig.RELEASE,
    smart: SmartOverrides = SmartOverrides(),
) {
    private val database = databases.catalog

    private val kept = databases.kept

    private val clock = Clock.systemUTC()

    private val resolver = context.contentResolver

    private val signals = PhoneSignals(context)

    private val phoneMedia = PhoneMediaStore(context)

    private val descriptors = SourceDescriptors(context.getSystemService(StorageManager::class.java))

    private val milestones = Milestones(context)

    private val build = AndroidBuild(context)

    private val secrets = KeystoreSecrets(context)

    val activity = Activity(clock)

    private val originals = Originals(context, activity)

    private val system = androidSystem(context, settingsStore, build, originals)

    private val engine =
        Engine(
            Platform(
                basics = androidBasics(clock),
                system = system,
                work = WorkPorts(signals.now, ProcessPresence, schedule) { WorkNotification.clearLeftOver(context) },
                library =
                    LibraryPorts(
                        drive,
                        secrets.cryptConfig,
                        phoneMedia,
                        AndroidPreviewCodec(descriptors, VideoFrames(context)),
                        AccessAlerts(context, clock),
                    ),
                media = MediaPorts(places = { context.bundledPlaces() }),
                smart = androidSmart(context, phoneMedia, system.files, schedule, smart),
                backup = androidBackup(context, secrets, milestones, build),
            ),
            databases,
            activity,
            config,
        )

    val reliability = Reliability(context, database, clock) { signals.now.value.metered }

    val downloads = OwnerDownloads(context)

    val reads =
        OwnerReads(
            context,
            database,
            kept,
            engine.files,
            engine.previews,
            originals,
            downloads,
            engine::ownerSource,
            phoneMedia,
            onPhone = {
                database.librarySourceQueries
                    .byId(it)
                    .executeAsOneOrNull()
                    ?.on_phone == 1L
            },
            openedOnMobile = { MobileData.Originals in engine.settings.value.onMobile },
            isMetered = { signals.now.value.metered },
            gate = engine.ownerReads,
        )

    val sync: LibrarySync = engine.sync

    val smartFeatures: SmartFeaturesOnPhone = engine.smartFeatures

    val backups =
        Backups(
            engine.libraryBackup,
            engine.backupKeys,
            resolver,
            clock,
            build.versionName,
            milestones,
            sync::keyChanged,
            sync::keyShown,
        )

    val library: Library = engine.library

    val issues: Issues = engine.issues

    val maintenance: Maintenance = engine.maintenance

    val health: Health = engine.health

    val folders: Folders = engine.folders

    val lanes: Lanes = engine.lanes

    internal val work: WorkLoop = engine.work

    internal val phoneWatch =
        PhoneWatch(
            context,
            engine.phoneIndex,
            started = ::start,
            hasPhone = folders::hasPhone,
            ownerIdle = engine.ownerReads::awaitIdle,
            updated = engine::checkAccess,
        )

    internal val playback =
        Playback(descriptors, activity, locate = { assetId ->
            database.previewQueries.contentOf(assetId).executeAsOneOrNull()?.let { content ->
                PlayableOriginal(content.name, content.size, content.motion_video_length) {
                    engine.ownerSource(content.source_id).open(content.locator, ReadPattern.Sequential)
                }
            }
        })

    /** See [Engine.start]. */
    suspend fun start() = engine.start()

    suspend fun setMark(assetIds: List<String>, mark: Mark, on: Boolean): ItemsChange =
        engine.setMark(assetIds, mark, on)

    suspend fun search(request: SearchRequest): SearchAnswer {
        val started = System.nanoTime()
        val answer = engine.search(request)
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

    suspend fun suggest(text: String): List<Suggestion> = engine.suggest(text)

    fun uiHidden() = engine.uiHidden()

    fun trimMemory() = engine.trimMemory()

    fun prepareSearch() = engine.prepareSearch()

    suspend fun facesShown(itemId: String): List<FaceInItem>? = engine.facesShown(itemId)

    suspend fun repair(assetIds: Set<String>, kinds: Set<RepairKind>): Int = engine.repair(assetIds, kinds)

    suspend fun deleteGone(ids: Set<Long>): GoneDeletion = engine.deleteGone(ids)

    suspend fun ignoreCheck(kind: CheckKind, ignored: Boolean) = engine.ignoreCheck(kind, ignored)

    suspend fun libraryFolders(): List<FolderStatus> = engine.libraryFolders()

    /** After the phone's media or the app's access to it changed. */
    fun phoneChanged() {
        phoneWatch.changed()
    }

    /** Removing the phone's own photos also ends their watch. */
    suspend fun removeFolder(sourceId: Long, fromLibrary: Boolean): RemoveFolderResult =
        engine.removeFolder(sourceId, fromLibrary).also { phoneChanged() }

    fun phoneAccess(): PhoneAccess = phoneMedia.access()

    suspend fun phoneThumbnail(assetId: String, side: Int): ByteArray? = engine.phoneThumbnail(assetId, side)

    /** [Engine.trash], with [confirm] showing Android's trash dialog. */
    suspend fun trash(assetIds: List<String>, move: TrashMove, confirm: suspend (IntentSender) -> Boolean): Int =
        engine.trash(assetIds, move) { files -> confirm(phoneMedia.trashRequest(files, move)) }

    suspend fun trashed(): List<TimelineItem> = engine.trashed()

    /** Lists what Android lets the app read, at once and again whenever it changes. */
    suspend fun addPhone(): AddFolderResult = engine.addPhone().also { phoneChanged() }

    suspend fun signIn(consent: suspend (IntentSender) -> Intent?): SignInResult =
        engine.signIn { drive.signIn(consent) }

    suspend fun addDriveFolder(folderId: String, name: String, encryption: Encryption): AddFolderResult =
        engine.addDriveFolder(folderId, name, encryption)

    suspend fun reconnectFolder(sourceId: Long, folderId: String, encryption: Encryption): AddFolderResult =
        engine.reconnectFolder(sourceId, folderId, encryption)

    internal suspend fun addFolder(kind: String, root: String, name: String): AddFolderResult =
        engine.addFolder(kind, root, name)

    suspend fun resolveHeldSweep(sourceId: Long, hide: Boolean): Long = engine.resolveHeldSweep(sourceId, hide)

    suspend fun showFolder(key: String): ShowFolderResult = engine.showFolder(key)

    suspend fun driveSpace(): DriveSpace? = engine.driveSpace()

    suspend fun indexNow(onMobileData: Boolean = false): Start = engine.indexNow(onMobileData)

    suspend fun readDetailsNow(onMobileData: Boolean = false): Start = engine.readDetailsNow(onMobileData)

    suspend fun downloadPreviewsNow(onMobileData: Boolean = false): Start = engine.downloadPreviewsNow(onMobileData)

    suspend fun syncNow(onMobileData: Boolean = false): SyncStatus = engine.syncNow(onMobileData)

    suspend fun mobileConsentNeeded(action: NowAction): Set<MobileData> = engine.mobileConsentNeeded(action)

    fun settings(): EngineSettings = engine.settings.value

    /** A timed pause has run its course. */
    suspend fun resumeDownloads() {
        engine.settings.resume()
    }

    suspend fun pauseDownloads() {
        engine.settings.pause()
    }

    suspend fun updateSettings(change: (EngineSettings) -> EngineSettings): EngineSettings =
        engine.settings.update(change)

    suspend fun previewEstimates(): List<PreviewEstimate> = engine.previewEstimates()

    suspend fun storage(): StorageUse = engine.storage()

    suspend fun clearOriginalCache(): Long = engine.clearOriginalCache()

    // A file, not text: the log is too long for a share's text.
    suspend fun diagnostics(preface: String): File {
        val settings = engine.settings.value
        val report =
            diagnosticsReport(
                context,
                database,
                reliability,
                health,
                settings,
                storage(),
                engine.settings.previewsSince(settings),
                engine.syncStore,
                clock.instant(),
            )
        return withContext(Dispatchers.IO) {
            originals.startShare().write("light-view-diagnostics.txt") { out ->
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

    fun status(): Flow<EngineStatus> = engine.status()

    fun settingsChanges(): Flow<EngineSettings> = engine.settings.flow

    fun libraryStatus(): Flow<LibraryStatus> = engine.libraryStatus()

    /**
     * As the app leaves, background runs are queued then, not when the loops end ([WorkLoop.appLeft]).
     * While the app is in sight, its loops run every lane.
     */
    private fun followTheApp(scope: CoroutineScope) {
        scope.launch(Dispatchers.Main) {
            start()
            val lifecycle = ProcessLifecycleOwner.get().lifecycle
            lifecycle.addObserver(
                LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_STOP) work.appLeft()
                },
            )
            delay(START_GRACE)
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                withContext(Dispatchers.IO) {
                    // Access may have changed in Settings meanwhile.
                    phoneChanged()
                    engine.opened()
                    coroutineScope {
                        launch { WorkNotification.whileOpen(context, lanes.status) }
                        engine.whileOpen()
                    }
                }
            }
        }
    }

    companion object {
        /**
         * Call once per process, off the main thread: it opens and may migrate the databases.
         * [scope] is the app's ([EngineHost.appScope]): the engine follows the app and the media store in it.
         */
        fun create(context: Context, scope: CoroutineScope): LightViewEngine {
            val app = context.applicationContext
            EngineLog.keepIn(LogFile(File(app.filesDir, "logs")))
            val fake = fakeDrive(app)
            return LightViewEngine(
                context = app,
                databases = EngineDatabases.open(app),
                settingsStore = SettingsStore(app),
                schedule = Schedule(app),
                drive = if (fake != null) FakeDriveAccess else DriveAuth(app),
                config = if (fake != null) EngineConfig(driveApi = fake) else EngineConfig.RELEASE,
            ).apply {
                followTheApp(scope)
                phoneWatch.start(scope)
            }
        }

        // Never in a release build.
        private fun fakeDrive(context: Context): String? {
            if (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return null
            return File(context.noBackupFilesDir, "fake-drive").takeIf { it.isFile }?.readText()?.trim()
        }
    }
}

internal const val TAG = "LightView"
