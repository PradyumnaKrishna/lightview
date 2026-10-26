// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview

import android.net.Uri
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import `in`.onpy.lightview.engine.android.LightViewEngine
import io.flutter.embedding.android.FlutterFragmentActivity
import io.flutter.embedding.engine.FlutterEngine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Hosts the Flutter UI and connects it to the library engine through the
 * Pigeon-generated [EngineHostApi] and [StatusStreamHandler].
 *
 * A fragment activity because the folder picker uses the Activity Result API.
 */
class MainActivity : FlutterFragmentActivity() {
    private val engine by lazy { LightViewEngine.get(this) }

    private var pendingPick: CompletableDeferred<Uri?>? = null
    private val pickFolder =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            pendingPick?.complete(uri)
            pendingPick = null
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleScope.launch { engine.ensureScheduled() }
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
        override suspend fun addFolder(): Boolean {
            // A second tap while the picker is open joins the pending request.
            val pick =
                pendingPick ?: CompletableDeferred<Uri?>().also {
                    pendingPick = it
                    pickFolder.launch(null)
                }
            val treeUri = pick.await() ?: return false
            engine.addFolder(treeUri)
            return true
        }

        override suspend fun removeFolder(folderId: Long) = engine.removeFolder(folderId)

        override fun indexNow() = engine.indexNow()

        override suspend fun setDailyBudget(bytes: Long) {
            engine.updateSettings { it.copy(dailyBudgetBytes = bytes) }
        }

        override suspend fun setWifiOnly(wifiOnly: Boolean) {
            engine.updateSettings { it.copy(wifiOnly = wifiOnly) }
        }
    }

    private inner class StatusEvents : StatusStreamHandler() {
        private var collector: Job? = null

        override fun onListen(p0: Any?, sink: PigeonEventSink<StatusMessage>) {
            collector?.cancel()
            collector = lifecycleScope.launch { engine.status().collect { sink.success(it.toMessage()) } }
        }

        override fun onCancel(p0: Any?) {
            collector?.cancel()
            collector = null
        }
    }
}
