// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.content.Context
import android.content.IntentSender
import android.content.pm.ApplicationInfo
import android.os.storage.StorageManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import `in`.onpy.lightview.engine.Engine
import `in`.onpy.lightview.engine.EngineConfig
import `in`.onpy.lightview.engine.Platform
import `in`.onpy.lightview.engine.android.auth.google.AccountLabels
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
import `in`.onpy.lightview.engine.android.media.Playback
import `in`.onpy.lightview.engine.android.media.SourceDescriptors
import `in`.onpy.lightview.engine.android.media.VideoFrames
import `in`.onpy.lightview.engine.android.media.androidBrowse
import `in`.onpy.lightview.engine.android.notices.AccessAlerts
import `in`.onpy.lightview.engine.android.notices.Milestones
import `in`.onpy.lightview.engine.android.notices.Notifications
import `in`.onpy.lightview.engine.android.notices.StorageNotice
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
import `in`.onpy.lightview.engine.android.work.BackgroundJobs
import `in`.onpy.lightview.engine.android.work.ProcessPresence
import `in`.onpy.lightview.engine.android.work.Schedule
import `in`.onpy.lightview.engine.android.work.WorkNotification
import `in`.onpy.lightview.engine.backup.sync.Sync
import `in`.onpy.lightview.engine.backup.sync.SyncStatus
import `in`.onpy.lightview.engine.browse.search.Search
import `in`.onpy.lightview.engine.browse.timeline.PeopleFaces
import `in`.onpy.lightview.engine.browse.timeline.PhoneItems
import `in`.onpy.lightview.engine.browse.timeline.PhoneTrash
import `in`.onpy.lightview.engine.browse.timeline.Timeline
import `in`.onpy.lightview.engine.browse.viewer.Exports
import `in`.onpy.lightview.engine.browse.viewer.Viewer
import `in`.onpy.lightview.engine.data.choices.ItemsChange
import `in`.onpy.lightview.engine.data.choices.Mark
import `in`.onpy.lightview.engine.data.db.Databases
import `in`.onpy.lightview.engine.library.LibraryPorts
import `in`.onpy.lightview.engine.library.connections.AccountPhotos
import `in`.onpy.lightview.engine.library.connections.Accounts
import `in`.onpy.lightview.engine.library.folders.Folders
import `in`.onpy.lightview.engine.library.tidy.GoneDeletion
import `in`.onpy.lightview.engine.library.tidy.Repairs
import `in`.onpy.lightview.engine.media.MediaPorts
import `in`.onpy.lightview.engine.smart.SmartFeaturesOnPhone
import `in`.onpy.lightview.engine.source.TrashMove
import `in`.onpy.lightview.engine.source.drive.DrivePicture
import `in`.onpy.lightview.engine.system.diagnostics.LogFile
import `in`.onpy.lightview.engine.system.health.Health
import `in`.onpy.lightview.engine.system.health.Issues
import `in`.onpy.lightview.engine.system.settings.Settings
import `in`.onpy.lightview.engine.system.status.Status
import `in`.onpy.lightview.engine.system.storage.PhoneStorage
import `in`.onpy.lightview.engine.work.Activity
import `in`.onpy.lightview.engine.work.Lanes
import `in`.onpy.lightview.engine.work.NowActions
import `in`.onpy.lightview.engine.work.START_GRACE
import `in`.onpy.lightview.engine.work.WorkLoop
import `in`.onpy.lightview.engine.work.WorkPorts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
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
 *   engine.folders.addDrive(account, folderId, name, cryptKey = null) // listed once, then indexed
 *   engine.status.flow.collect { render(it) }
 */
class LightViewEngine internal constructor(
    private val context: Context,
    databases: Databases,
    settingsStore: SettingsStore,
    schedule: BackgroundJobs,
    val drive: DriveAccess = SignedOut,
    config: EngineConfig = EngineConfig.RELEASE,
    smart: SmartOverrides = SmartOverrides(),
) {
    private val database = databases.catalog

    private val clock = Clock.systemUTC()

    private val basics = androidBasics(clock)

    private val resolver = context.contentResolver

    private val signals = PhoneSignals(context)

    private val phoneMedia = PhoneMediaStore(context)

    private val descriptors = SourceDescriptors(context.getSystemService(StorageManager::class.java))

    private val milestones = Milestones(context)

    private val build = AndroidBuild(context)

    private val secrets = KeystoreSecrets(context)

    val activity = Activity(clock)

    private val originals = Originals(context, activity)

    val downloads = OwnerDownloads(context)

    private val system =
        androidSystem(context, settingsStore, build, androidBrowse(context, phoneMedia, originals, downloads))

    private val engine =
        Engine(
            Platform(
                basics = basics,
                system = system,
                work =
                    WorkPorts(signals.now, ProcessPresence, schedule, StorageNotice(context, clock)) {
                        WorkNotification.clearLeftOver(context)
                    },
                library = LibraryPorts(drive, secrets.cryptConfig, phoneMedia, AccessAlerts(context, clock)),
                media =
                    MediaPorts({ context.bundledPlaces() }, AndroidPreviewCodec(descriptors, VideoFrames(context))),
                smart = androidSmart(context, phoneMedia, system.files, schedule, smart),
                backup = androidBackup(context, secrets, milestones, build),
            ),
            databases,
            activity,
            config,
        )

    val reliability = Reliability(context, database, clock, basics.io) { signals.now.value.metered }

    val sync: Sync = engine.sync

    val smartFeatures: SmartFeaturesOnPhone = engine.smartFeatures

    val backups = Backups(engine.backup, resolver, clock, build.versionName, milestones, basics.io)

    val timeline: Timeline = engine.timeline

    val peopleFaces: PeopleFaces = engine.peopleFaces

    val phoneItems: PhoneItems = engine.phoneItems

    val viewer: Viewer = engine.viewer

    val exports: Exports = engine.exports

    val search: Search = engine.search

    val issues: Issues = engine.issues

    val repairs: Repairs = engine.repairs

    val health: Health = engine.health

    val status: Status = engine.status

    val settings: Settings = engine.settings

    val now: NowActions = engine.now

    val storage: PhoneStorage = engine.storage

    val folders: Folders = engine.folders

    val accounts: Accounts = engine.accounts

    val accountLabels = AccountLabels(context)

    val accountPhotos =
        AccountPhotos(File(context.noBackupFilesDir, "account-photos")) { account ->
            DrivePicture(drive.tokens(account), config.driveApi).fetch()
        }

    internal val lanes: Lanes = engine.lanes

    internal val work: WorkLoop = engine.work

    internal val phoneWatch =
        PhoneWatch(
            context = context,
            index = engine.phoneIndex,
            started = ::start,
            updated = accounts::checkAccess,
        )

    internal val playback = Playback(descriptors, activity, locate = engine.viewer::forPlayer)

    /** See [Engine.start]. */
    suspend fun start() = engine.start()

    suspend fun setMark(assetIds: List<String>, mark: Mark, on: Boolean): ItemsChange =
        engine.setMark(assetIds, mark, on)

    fun uiHidden() = engine.uiHidden()

    fun trimMemory() = engine.trimMemory()

    fun prepareSearch() = engine.prepareSearch()

    fun deleteGone(ids: Set<Long>): GoneDeletion = engine.deleteGone(ids)

    /** After the phone's media or the app's access to it changed. */
    fun phoneChanged(reselected: Boolean = false) {
        phoneWatch.changed(reselected)
    }

    /** [PhoneTrash.trash], with [confirm] showing Android's trash dialog: the only way the app moves them. */
    suspend fun trash(assetIds: List<String>, move: TrashMove, confirm: suspend (IntentSender) -> Boolean): Int =
        engine.phoneTrash.trash(assetIds, move) { files -> confirm(phoneMedia.trashRequest(files, move)) }

    suspend fun syncNow(onMobileData: Boolean): SyncStatus = engine.syncNow(onMobileData)

    // A file, not text: the log is too long for a share's text.
    suspend fun writeDiagnostics(preface: String): File {
        val report = diagnosticsReport(context, reliability, engine.diagnostics, clock.instant(), basics.io)
        return withContext(basics.io) {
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
                withContext(basics.io) {
                    // Access may have changed in Settings meanwhile.
                    phoneChanged()
                    coroutineScope {
                        launch { WorkNotification.whileOpen(context, lanes.status) }
                        work.whileOpen(signals.now)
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
            Notifications.followLocale(app)
            val fake = fakeDrive(app)
            return LightViewEngine(
                context = app,
                databases = EngineDatabases.open(app),
                settingsStore = SettingsStore(app),
                schedule = Schedule(app),
                drive = if (fake != null) FakeDriveAccess() else DriveAuth(app),
                config = if (fake != null) EngineConfig(driveApi = fake) else EngineConfig.RELEASE,
            ).apply {
                followTheApp(scope)
                phoneWatch.start(scope)
                scope.launch { work.phoneAsked.collect { phoneChanged() } }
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
