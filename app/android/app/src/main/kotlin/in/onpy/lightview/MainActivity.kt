// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview

import android.net.Uri
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import `in`.onpy.lightview.engine.android.AddFolderResult
import `in`.onpy.lightview.engine.android.LightViewEngine
import `in`.onpy.lightview.engine.android.RemoveFolderResult
import `in`.onpy.lightview.engine.android.SetBudgetResult
import io.flutter.embedding.android.FlutterFragmentActivity
import io.flutter.embedding.engine.FlutterEngine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
    /** The first call opens and may migrate the databases, so it happens off the main thread. */
    private suspend fun engine() = withContext(Dispatchers.IO) { LightViewEngine.get(applicationContext) }

    private var pendingPick: CompletableDeferred<Uri?>? = null
    private val pickFolder =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            pendingPick?.complete(uri)
            pendingPick = null
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleScope.launch { engine().ensureScheduled() }
    }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        val messenger = flutterEngine.dartExecutor.binaryMessenger
        EngineHostApi.setUp(messenger, HostApi())
        StatusStreamHandler.register(messenger, StatusEvents())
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
