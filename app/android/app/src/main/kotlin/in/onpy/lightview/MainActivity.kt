// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview

import android.Manifest
import android.app.ActivityManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricManager.Authenticators
import android.hardware.biometrics.BiometricPrompt
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.PowerManager
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import `in`.onpy.lightview.engine.android.EngineHost
import `in`.onpy.lightview.engine.android.RemoveFolderResult
import `in`.onpy.lightview.engine.android.RestoreFile
import `in`.onpy.lightview.engine.android.SetBudgetResult
import `in`.onpy.lightview.engine.android.work.NotificationTap
import io.flutter.embedding.android.FlutterFragmentActivity
import io.flutter.embedding.engine.FlutterEngine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.time.Instant
import java.time.LocalDate
import kotlin.coroutines.resume

/**
 * Hosts the Flutter UI and connects it to the library engine through the
 * Pigeon-generated [EngineHostApi] and [StatusStreamHandler].
 *
 * Expected outcomes cross the bridge as Pigeon enums; an exception reaching Dart
 * means a bug. A fragment activity because the folder picker uses the Activity
 * Result API.
 */
class MainActivity : FlutterFragmentActivity() {
    /**
     * The engine, resolved once off the main thread (the first use opens and may migrate
     * the databases). Awaiting a completed Deferred does not suspend, so calls keep their order.
     * Lazy, because `application` is set only once the activity is attached, after construction.
     */
    private val engineReady by lazy { lifecycleScope.async(Dispatchers.IO) { (application as EngineHost).engine } }

    private suspend fun engine() = engineReady.await()

    private var pendingPick: CompletableDeferred<Uri?>? = null
    private val pickFolder =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            pendingPick?.complete(uri)
            pendingPick = null
        }

    private var pendingImport: CompletableDeferred<Uri?>? = null
    private var pendingConfig: CompletableDeferred<Uri?>? = null

    /** Picks an rclone.conf; read once, with no lasting grant. */
    private val pickConfig =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            pendingConfig?.complete(uri)
            pendingConfig = null
        }

    /** The full backup the user picked to restore from, until it is staged. */
    private var pickedBackup: Uri? = null

    /** Picks a choices export or full backup to restore from; read once, with no lasting grant. */
    private val pickImport =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            pendingImport?.complete(uri)
            pendingImport = null
        }

    private var pendingBatteryPrompt: CompletableDeferred<Unit>? = null

    /** Android's own prompt to exempt the app from battery optimisation; the app cannot exempt itself. */
    private val askBatteryExemption =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            pendingBatteryPrompt?.complete(Unit)
            pendingBatteryPrompt = null
        }

    /** Either answer is fine: without the permission, background work still runs, just without a notification. */
    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    /** A notification tap asked for the Activity page; the app takes it once, when it shows. */
    @Volatile private var activityRequested = false

    private fun noteOpenRequest(intent: Intent) {
        if (intent.getStringExtra(NotificationTap.EXTRA) != NotificationTap.ACTIVITY) return
        activityRequested = true
        // Not again when the activity is recreated from the same intent.
        intent.removeExtra(NotificationTap.EXTRA)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        noteOpenRequest(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        noteOpenRequest(intent)
        lifecycleScope.launch { engine().ensureScheduled() }
        // The open app has no job quota: work on the library while it is on screen.
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { engine().workWhileOpen() } }
        lifecycleScope.launch { askForNotificationsOnceThereIsALibrary() }
    }

    /**
     * Asks for the notification permission (Android 13+) in context: once the library
     * has a folder, so background passes can show that they are working, with their
     * Pause action. Asked at most once; the user can change it in system settings afterwards.
     */
    private suspend fun askForNotificationsOnceThereIsALibrary() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        val prefs = getPreferences(MODE_PRIVATE)
        if (prefs.getBoolean(ASKED_NOTIFICATIONS, false)) return
        engine().status().first { it.folders.isNotEmpty() }
        prefs.edit().putBoolean(ASKED_NOTIFICATIONS, true).apply()
        askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        val messenger = flutterEngine.dartExecutor.binaryMessenger
        EngineHostApi.setUp(messenger, HostApi())
        StatusStreamHandler.register(messenger, StatusEvents())
        DebugHooks.register(messenger, lifecycleScope, ::engine, applicationContext)
    }

    override fun cleanUpFlutterEngine(flutterEngine: FlutterEngine) {
        EngineHostApi.setUp(flutterEngine.dartExecutor.binaryMessenger, null)
        super.cleanUpFlutterEngine(flutterEngine)
    }

    private inner class HostApi : EngineHostApi {
        override fun takeActivityRequest(): Boolean = activityRequested.also { activityRequested = false }

        override suspend fun addFolder(): AddFolderOutcome {
            // A second tap while the picker is open joins the pending request.
            val pick =
                pendingPick ?: CompletableDeferred<Uri?>().also {
                    pendingPick = it
                    pickFolder.launch(null)
                }
            val treeUri = pick.await() ?: return AddFolderOutcome.CANCELLED
            return engine().addFolder(treeUri).toOutcome()
        }

        override suspend fun removeFolder(folderId: Long) =
            when (engine().removeFolder(folderId)) {
                RemoveFolderResult.Removed -> RemoveFolderOutcome.REMOVED
                RemoveFolderResult.NotFound -> RemoveFolderOutcome.NOT_FOUND
            }

        override suspend fun resolveHeldSweep(folderId: Long, hide: Boolean) = engine().resolveHeldSweep(folderId, hide)

        override suspend fun indexNow() = engine().indexNow()

        override suspend fun downloadPreviewsNow() = engine().downloadPreviewsNow()

        override suspend fun viewOriginal(id: String) = engine().viewOriginal(id).toMessage()

        override suspend fun saveOriginal(id: String) = engine().saveOriginal(id).toMessage()

        override suspend fun keptPreviews(ids: List<String>) = engine().keptPreviews(ids)

        override suspend fun shareOriginals(ids: List<String>) = engine().shareOriginals(ids).map { it.toMessage() }

        override suspend fun readDetailsNow() = engine().readDetailsNow()

        override suspend fun setOriginalCacheBytes(bytes: Long) = engine().setOriginalCacheBytes(bytes)

        override suspend fun storage() =
            engine().storage().let {
                StorageMessage(
                    previewBytes = it.previewBytes,
                    thumbnailBytes = it.thumbnailBytes,
                    detailBytes = it.detailBytes,
                    catalogBytes = it.catalogBytes,
                    otherBytes = it.otherBytes,
                    originalCacheBytes = it.originalCacheBytes,
                )
            }

        override suspend fun clearOriginalCache() = engine().clearOriginals()

        override suspend fun setWorkInForeground(on: Boolean) = engine().setWorkInForeground(on)

        override suspend fun setGroupByDate(on: Boolean) = engine().setGroupByDate(on)

        override suspend fun setTimelineColumns(columns: Long) = engine().setTimelineColumns(columns.toInt())

        override suspend fun setHealthIgnored(kind: HealthKind, ignored: Boolean) =
            engine().setHealthIgnored(kind.toEngine(), ignored)

        override suspend fun activity() = engine().activity.snapshot().toMessage()

        override suspend fun reliability(): ReliabilityMessage {
            val engine = engine()
            val ignored = engine.settings().ignoredHealth
            return ReliabilityMessage(
                checks = engine.reliability.checks().map { it.toMessage(ignored = it.kind in ignored) },
                runs = engine.reliability.recentRuns().map { it.toMessage() },
            )
        }

        override suspend fun diagnosticsReport() = engine().diagnostics()

        override fun openSystemSettings(page: SystemSettingsPage): Boolean =
            when (page) {
                SystemSettingsPage.NEVER_SLEEPING -> openFirst(neverSleepingPages())
                SystemSettingsPage.APP_DETAILS -> openFirst(listOf(appDetails()))
            }

        override suspend fun problems() = engine().problems.list().map { it.toMessage() }

        override suspend fun unlistedFolders() = engine().problems.folders().map { it.toMessage() }

        override suspend fun syncAgain(ids: List<String>) = engine().problems.syncAgain(ids).toLong()

        override suspend fun retryAllProblems() = engine().problems.retryAll()

        override suspend fun ignoreProblems(ids: List<String>) = engine().problems.ignore(ids)

        override suspend fun unignoreProblems(ids: List<String>) = engine().problems.unignore(ids)

        override suspend fun setDailyBudget(bytes: Long) =
            when (engine().setDailyBudget(bytes)) {
                SetBudgetResult.Updated -> SetBudgetOutcome.UPDATED
                SetBudgetResult.InvalidBudget -> SetBudgetOutcome.INVALID_BUDGET
            }

        override suspend fun setMobileData(choice: MobileDataChoice) = engine().setMobileData(choice.toEngine())

        override suspend fun setPreviewScope(scope: PreviewScopeChoice) = engine().setPreviewScope(scope.toEngine())

        override suspend fun previewEstimates() = engine().previewEstimates().map { it.toMessage() }

        override suspend fun pauseDownloadsUntil(untilMillis: Long) =
            engine().pauseDownloadsUntil(Instant.ofEpochMilli(untilMillis))

        override suspend fun timelineDays(folderId: Long?) = engine().timeline.days(folderId).map { it.toMessage() }

        override suspend fun timelineItems(fromEpochDay: Long, untilEpochDay: Long, folderId: Long?) =
            engine()
                .timeline
                .between(LocalDate.ofEpochDay(fromEpochDay), LocalDate.ofEpochDay(untilEpochDay), folderId)
                .map { it.toMessage() }

        override suspend fun folderEntries() = engine().timeline.folders().map { it.toMessage() }

        override suspend fun folderItems(folderId: Long, path: String) =
            engine().timeline.inFolder(folderId, path).map { it.toMessage() }

        override suspend fun itemDetails(id: String) = engine().timeline.details(id)?.toMessage()

        override suspend fun openItem(id: String) = engine().open(id).toMessage()

        override fun requestVisible(ids: List<String>) {
            lifecycleScope.launch { engine().requestVisible(ids) }
        }

        override suspend fun setMastersWhileChargingOnly(chargingOnly: Boolean) =
            engine().setMastersWhileChargingOnly(chargingOnly)

        override suspend fun setDownloadsPaused(paused: Boolean) = engine().setDownloadsPaused(paused)

        override suspend fun setMark(ids: List<String>, kind: MarkKind, on: Boolean) =
            engine().choices.setMark(ids, kind.toMark(), on).toMessage()

        override suspend fun markedItems(kind: MarkKind) =
            with(engine().timeline) {
                when (kind) {
                    MarkKind.FAVORITE -> favorites()
                    MarkKind.ARCHIVED -> archived()
                    MarkKind.HIDDEN -> hidden()
                }
            }.map { it.toMessage() }

        override suspend fun albums() = engine().timeline.albums().map { it.toMessage() }

        override suspend fun albumItems(albumId: String) = engine().timeline.inAlbum(albumId).map { it.toMessage() }

        override suspend fun createAlbum(name: String) = engine().choices.createAlbum(name).toMessage()

        override suspend fun renameAlbum(albumId: String, name: String) =
            engine().choices.renameAlbum(albumId, name).toMessage()

        override suspend fun deleteAlbum(albumId: String) = engine().choices.deleteAlbum(albumId).toMessage()

        override suspend fun addToAlbum(albumId: String, ids: List<String>) =
            engine().choices.addToAlbum(albumId, ids).toMessage()

        override suspend fun removeFromAlbum(albumId: String, ids: List<String>) =
            engine().choices.removeFromAlbum(albumId, ids).toMessage()

        override suspend fun setAlbumCover(albumId: String, itemId: String?) =
            engine().choices.setAlbumCover(albumId, itemId).toMessage()

        override suspend fun search(query: SearchMessage) =
            engine().timeline.search(query.toQuery()).map { it.toMessage() }

        override suspend fun cameras() = engine().timeline.cameras()

        override suspend fun places() = engine().timeline.places().map { it.toMessage() }

        override suspend fun authenticate(title: String) = askForCredential(title)

        override fun setSecureScreen(secure: Boolean) {
            if (secure) {
                window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }

        override suspend fun setAppLock(enabled: Boolean) = engine().setAppLock(enabled)

        override suspend fun exportChoices() = engine().choices.export().toMessage()

        override suspend fun importRcloneConfig(): RcloneImportMessage {
            val pick =
                pendingConfig ?: CompletableDeferred<Uri?>().also {
                    pendingConfig = it
                    // rclone.conf has no registered type; the import checks what it reads.
                    pickConfig.launch(arrayOf("*/*"))
                }
            val file =
                pick.await()
                    ?: return RcloneImportMessage(RcloneImportOutcome.CANCELLED, emptyList(), emptyList(), null)
            return engine().importRcloneConfig(file).toMessage()
        }

        override suspend fun rcloneRemotes() = engine().rcloneRemotes()

        override suspend fun rcloneClients() = engine().rcloneClients()

        override suspend fun addRcloneFolder(remote: String, path: String) =
            engine().addRcloneFolder(remote, path).toOutcome()

        override suspend fun allowBackgroundWork(): BackgroundWorkState {
            if (backgroundWorkState() == BackgroundWorkState.ALLOWED) return BackgroundWorkState.ALLOWED
            val prompt =
                pendingBatteryPrompt ?: CompletableDeferred<Unit>().also {
                    pendingBatteryPrompt = it
                    askBatteryExemption.launch(
                        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")),
                    )
                }
            prompt.await()
            return backgroundWorkState()
        }

        override suspend fun exportFullBackup(includePreviews: Boolean) =
            engine().backups.export(includePreviews).toMessage()

        override suspend fun backupProgress() = engine().backups.progress()?.toMessage()

        override suspend fun pickRestore(): RestoreMessage {
            val pick =
                pendingImport ?: CompletableDeferred<Uri?>().also {
                    pendingImport = it
                    pickImport.launch(
                        arrayOf("application/zip", "application/json", "application/octet-stream", "text/plain"),
                    )
                }
            val file = pick.await() ?: return RestoreMessage(RestoreOutcome.CANCELLED, null, null, null)
            val opened = engine().backups.open(file)
            pickedBackup = file.takeIf { opened is RestoreFile.Backup }
            return opened.toMessage()
        }

        override suspend fun stageRestore(): RestoreStageMessage {
            val file = pickedBackup ?: return RestoreStageMessage(RestoreStageOutcome.NOTHING_PICKED, null)
            return engine().backups.stage(file).toMessage()
        }

        override fun restartApp() {
            // A new task for the launcher activity, then a fresh process: the engine
            // applies a staged restore when it next opens its databases.
            startActivity(Intent.makeRestartActivityTask(ComponentName(this@MainActivity, MainActivity::class.java)))
            Runtime.getRuntime().exit(0)
        }
    }

    /**
     * Samsung's "Never sleeping apps" list (its documented intent), then Device care's
     * battery page, then the app's details: older One UI versions lack the first.
     */
    private fun neverSleepingPages() =
        listOf(
            Intent("com.samsung.android.sm.ACTION_OPEN_CHECKABLE_LISTACTIVITY")
                .setPackage("com.samsung.android.lool")
                .putExtra("activity_type", 2),
            Intent().setComponent(
                ComponentName("com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity"),
            ),
            appDetails(),
        )

    private fun appDetails() = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))

    /** Starts the first of [intents] that resolves; false when none does. */
    private fun openFirst(intents: List<Intent>): Boolean {
        for (intent in intents) {
            try {
                startActivity(intent)
                return true
            } catch (_: ActivityNotFoundException) {
                continue
            } catch (_: SecurityException) {
                continue
            }
        }
        return false
    }

    /**
     * What battery management allows. The exemption also lifts power saving's hold and
     * the standby bucket's daily quota: on a Samsung tablet, an app the system had moved to
     * the "rare" bucket got about ten minutes of background work a day.
     */
    private fun backgroundWorkState(): BackgroundWorkState {
        val power = getSystemService(PowerManager::class.java)
        return when {
            power.isIgnoringBatteryOptimizations(packageName) -> {
                BackgroundWorkState.ALLOWED
            }

            power.isPowerSaveMode || getSystemService(ActivityManager::class.java).isBackgroundRestricted -> {
                BackgroundWorkState.BLOCKED
            }

            else -> {
                BackgroundWorkState.LIMITED
            }
        }
    }

    /**
     * Asks for the device's biometric or screen-lock credential with the platform
     * prompt (Android 11+ accepts both in one prompt, so no library is needed).
     */
    private suspend fun askForCredential(title: String): AuthOutcome {
        val allowed = Authenticators.BIOMETRIC_STRONG or Authenticators.DEVICE_CREDENTIAL
        val manager = getSystemService(BiometricManager::class.java)
        if (manager.canAuthenticate(allowed) != BiometricManager.BIOMETRIC_SUCCESS) {
            return AuthOutcome.UNAVAILABLE
        }
        return suspendCancellableCoroutine { result ->
            val cancel = CancellationSignal()
            result.invokeOnCancellation { cancel.cancel() }
            BiometricPrompt
                .Builder(this)
                .setTitle(title)
                .setAllowedAuthenticators(allowed)
                .build()
                .authenticate(
                    cancel,
                    mainExecutor,
                    object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(r: BiometricPrompt.AuthenticationResult) {
                            if (result.isActive) result.resume(AuthOutcome.PASSED)
                        }

                        // Cancelled, locked out, or too many attempts; a single failed
                        // fingerprint only lets the prompt try again.
                        override fun onAuthenticationError(code: Int, message: CharSequence) {
                            if (result.isActive) result.resume(AuthOutcome.FAILED)
                        }
                    },
                )
        }
    }

    private companion object {
        const val ASKED_NOTIFICATIONS = "asked_notifications"
    }

    private inner class StatusEvents : StatusStreamHandler() {
        private var collector: Job? = null

        override fun onListen(p0: Any?, sink: PigeonEventSink<StatusMessage>) {
            collector?.cancel()
            collector = lifecycleScope.launch { engine().status().collect { sink.success(it.toMessage()) } }
        }

        override fun onCancel(p0: Any?) {
            collector?.cancel()
            collector = null
        }
    }
}
