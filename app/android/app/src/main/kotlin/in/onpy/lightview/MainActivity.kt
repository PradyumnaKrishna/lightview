// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.lifecycle.lifecycleScope
import `in`.onpy.lightview.engine.android.EngineHost
import `in`.onpy.lightview.host.ActivityRequests
import `in`.onpy.lightview.host.BackupHost
import `in`.onpy.lightview.host.ChoicesHost
import `in`.onpy.lightview.host.DeviceHost
import `in`.onpy.lightview.host.HealthHost
import `in`.onpy.lightview.host.LibraryHost
import `in`.onpy.lightview.host.SettingsHost
import `in`.onpy.lightview.host.SourcesHost
import `in`.onpy.lightview.host.StatusHost
import `in`.onpy.lightview.host.ViewerHost
import `in`.onpy.lightview.host.backup.BackupApi
import `in`.onpy.lightview.host.choices.ChoicesApi
import `in`.onpy.lightview.host.device.DeviceApi
import `in`.onpy.lightview.host.health.HealthApi
import `in`.onpy.lightview.host.library.LibraryApi
import `in`.onpy.lightview.host.settings.SettingsApi
import `in`.onpy.lightview.host.settings.SettingsStreamHandler
import `in`.onpy.lightview.host.sources.SourcesApi
import `in`.onpy.lightview.host.status.StatusStreamHandler
import `in`.onpy.lightview.host.viewer.ViewerApi
import io.flutter.embedding.android.FlutterFragmentActivity
import io.flutter.embedding.engine.FlutterEngine

/**
 * Hosts the Flutter UI and the contract v2 hosts, which only map messages
 * to the engine the application owns. A fragment activity, as the biometric prompt needs.
 */
class MainActivity : FlutterFragmentActivity() {
    // Registered as the activity is created, before Flutter asks for any of them.
    private val requests = ActivityRequests(this)

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        val messenger = flutterEngine.dartExecutor.binaryMessenger
        val engine = { (application as EngineHost).engine }
        val settings = SettingsHost(lifecycleScope, engine)
        SettingsApi.setUp(messenger, settings)
        SettingsStreamHandler.register(messenger, settings)
        StatusStreamHandler.register(messenger, StatusHost(lifecycleScope, engine))
        LibraryApi.setUp(messenger, LibraryHost(engine))
        ChoicesApi.setUp(messenger, ChoicesHost(engine))
        ViewerApi.setUp(messenger, ViewerHost(engine))
        SourcesApi.setUp(messenger, SourcesHost(engine, requests, contentResolver))
        HealthApi.setUp(messenger, HealthHost(engine, packageName, ::show))
        DeviceApi.setUp(messenger, DeviceHost(this, engine))
        BackupApi.setUp(messenger, BackupHost(engine, requests, contentResolver))
    }

    private fun show(intent: Intent): Boolean =
        try {
            startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        }

    override fun onDestroy() {
        requests.close()
        super.onDestroy()
    }
}
