// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import `in`.onpy.lightview.engine.android.AddFolderResult
import `in`.onpy.lightview.engine.android.EngineHost
import `in`.onpy.lightview.engine.android.RemoveFolderResult
import `in`.onpy.lightview.engine.android.SetBudgetResult
import io.flutter.embedding.android.FlutterFragmentActivity
import io.flutter.embedding.engine.FlutterEngine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.YearMonth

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

    /** Either answer is fine: without the permission, previews still download, just without a notification. */
    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleScope.launch { engine().ensureScheduled() }
        lifecycleScope.launch { askForNotificationsWhenPreviewsStart() }
    }

    /**
     * Asks for the notification permission (Android 13+) in context: the first time
     * there are previews to download, whose notification carries their Pause action.
     * Asked at most once; the user can change it in system settings afterwards.
     */
    private suspend fun askForNotificationsWhenPreviewsStart() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        val prefs = getPreferences(MODE_PRIVATE)
        if (prefs.getBoolean(ASKED_NOTIFICATIONS, false)) return
        engine().previewsPending().first { it }
        prefs.edit().putBoolean(ASKED_NOTIFICATIONS, true).apply()
        askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        val messenger = flutterEngine.dartExecutor.binaryMessenger
        EngineHostApi.setUp(messenger, HostApi())
        StatusStreamHandler.register(messenger, StatusEvents())
        DebugHooks.register(messenger, lifecycleScope, ::engine)
    }

    override fun cleanUpFlutterEngine(flutterEngine: FlutterEngine) {
        EngineHostApi.setUp(flutterEngine.dartExecutor.binaryMessenger, null)
        super.cleanUpFlutterEngine(flutterEngine)
    }

    private inner class HostApi : EngineHostApi {
        override suspend fun addFolder(): AddFolderOutcome {
            // A second tap while the picker is open joins the pending request.
            val pick =
                pendingPick ?: CompletableDeferred<Uri?>().also {
                    pendingPick = it
                    pickFolder.launch(null)
                }
            val treeUri = pick.await() ?: return AddFolderOutcome.CANCELLED
            return when (engine().addFolder(treeUri)) {
                is AddFolderResult.Added -> AddFolderOutcome.ADDED
                is AddFolderResult.AlreadyAdded -> AddFolderOutcome.ALREADY_ADDED
                AddFolderResult.GrantRejected -> AddFolderOutcome.PERMISSION_REJECTED
            }
        }

        override suspend fun removeFolder(folderId: Long) =
            when (engine().removeFolder(folderId)) {
                RemoveFolderResult.Removed -> RemoveFolderOutcome.REMOVED
                RemoveFolderResult.NotFound -> RemoveFolderOutcome.NOT_FOUND
            }

        override suspend fun indexNow() = engine().indexNow()

        override suspend fun setDailyBudget(bytes: Long) =
            when (engine().setDailyBudget(bytes)) {
                SetBudgetResult.Updated -> SetBudgetOutcome.UPDATED
                SetBudgetResult.InvalidBudget -> SetBudgetOutcome.INVALID_BUDGET
            }

        override suspend fun setWifiOnly(wifiOnly: Boolean) = engine().setWifiOnly(wifiOnly)

        override suspend fun timelineMonths(folderId: Long?) = engine().timeline.months(folderId).map { it.toMessage() }

        override suspend fun timelineMonth(year: Long, month: Long, folderId: Long?) =
            engine().timeline.month(YearMonth.of(year.toInt(), month.toInt()), folderId).map { it.toMessage() }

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

        override suspend fun setPreviewsPaused(paused: Boolean) = engine().setPreviewsPaused(paused)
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
