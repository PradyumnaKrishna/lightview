// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.lifecycle.lifecycleScope
import `in`.onpy.lightview.engine.android.EngineHost
import `in`.onpy.lightview.host.AccountsHost
import `in`.onpy.lightview.host.ActivityHost
import `in`.onpy.lightview.host.ActivityRequests
import `in`.onpy.lightview.host.AnalysisHost
import `in`.onpy.lightview.host.BackupHost
import `in`.onpy.lightview.host.BackupProgressHost
import `in`.onpy.lightview.host.ChoicesHost
import `in`.onpy.lightview.host.ContactsHost
import `in`.onpy.lightview.host.DeviceHost
import `in`.onpy.lightview.host.EngineCalls
import `in`.onpy.lightview.host.ExportProgressHost
import `in`.onpy.lightview.host.GoogleClientHost
import `in`.onpy.lightview.host.HealthHost
import `in`.onpy.lightview.host.LibraryHost
import `in`.onpy.lightview.host.NavigationHost
import `in`.onpy.lightview.host.PeopleHost
import `in`.onpy.lightview.host.RestoreProgressHost
import `in`.onpy.lightview.host.SearchHost
import `in`.onpy.lightview.host.SettingsHost
import `in`.onpy.lightview.host.SourcesHost
import `in`.onpy.lightview.host.StatusHost
import `in`.onpy.lightview.host.SyncHost
import `in`.onpy.lightview.host.SyncStatusHost
import `in`.onpy.lightview.host.ViewerHost
import `in`.onpy.lightview.host.accounts.AccountsApi
import `in`.onpy.lightview.host.analysis.AnalysisApi
import `in`.onpy.lightview.host.analysis.SmartFeaturesStreamHandler
import `in`.onpy.lightview.host.backup.BackupApi
import `in`.onpy.lightview.host.backup.BackupProgressStreamHandler
import `in`.onpy.lightview.host.backup.RestoreProgressStreamHandler
import `in`.onpy.lightview.host.choices.ChoicesApi
import `in`.onpy.lightview.host.device.ActivityStreamHandler
import `in`.onpy.lightview.host.device.DeviceApi
import `in`.onpy.lightview.host.device.NavigationStreamHandler
import `in`.onpy.lightview.host.googleclient.GoogleClientApi
import `in`.onpy.lightview.host.health.HealthApi
import `in`.onpy.lightview.host.library.LibraryApi
import `in`.onpy.lightview.host.people.ContactsApi
import `in`.onpy.lightview.host.people.PeopleApi
import `in`.onpy.lightview.host.people.PeopleStreamHandler
import `in`.onpy.lightview.host.search.SearchApi
import `in`.onpy.lightview.host.settings.SettingsApi
import `in`.onpy.lightview.host.settings.SettingsStreamHandler
import `in`.onpy.lightview.host.sources.SourcesApi
import `in`.onpy.lightview.host.status.StatusStreamHandler
import `in`.onpy.lightview.host.sync.SyncApi
import `in`.onpy.lightview.host.sync.SyncStatusStreamHandler
import `in`.onpy.lightview.host.viewer.ExportProgressStreamHandler
import `in`.onpy.lightview.host.viewer.ViewerApi
import io.flutter.embedding.android.FlutterFragmentActivity
import io.flutter.embedding.engine.FlutterEngine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** A fragment activity, as the biometric prompt needs. */
class MainActivity : FlutterFragmentActivity() {
    // Registered as the activity is created, before Flutter asks for any of them.
    private val requests = ActivityRequests(this)
    private val navigation = NavigationHost(lifecycleScope)

    private val engine = EngineCalls { (application as EngineHost).engine }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        navigation.take(intent)
        lifecycleScope.launch { askForNotificationsOnceThereIsALibrary() }
    }

    /** Asked once the library has a folder, so background passes can show their Pause action; at most once. */
    private suspend fun askForNotificationsOnceThereIsALibrary() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        val prefs = getPreferences(MODE_PRIVATE)
        if (prefs.getBoolean(ASKED_NOTIFICATIONS, false)) return
        // Built off the main thread: its first use registers with system services, which can stall.
        val status = engine { status.flow }
        status.first { it.folders.isNotEmpty() }
        prefs.edit().putBoolean(ASKED_NOTIFICATIONS, true).apply()
        requests.permission(Manifest.permission.POST_NOTIFICATIONS)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        navigation.take(intent)
    }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        val messenger = flutterEngine.dartExecutor.binaryMessenger
        val settings = SettingsHost(lifecycleScope, engine)
        SettingsApi.setUp(messenger, settings)
        SettingsStreamHandler.register(messenger, settings)
        StatusStreamHandler.register(messenger, StatusHost(lifecycleScope, engine))
        LibraryApi.setUp(messenger, LibraryHost(engine, requests))
        SearchApi.setUp(messenger, SearchHost(lifecycleScope, engine))
        ChoicesApi.setUp(messenger, ChoicesHost(engine))
        ViewerApi.setUp(messenger, ViewerHost(lifecycleScope, engine, this, ::show))
        AccountsApi.setUp(messenger, AccountsHost(engine, requests))
        SourcesApi.setUp(messenger, SourcesHost(this, engine, requests, contentResolver, ::showAppSettings))
        GoogleClientApi.setUp(messenger, GoogleClientHost(engine, requests, contentResolver))
        HealthApi.setUp(messenger, HealthHost(engine, ::show, ::showAppSettings))
        DeviceApi.setUp(messenger, DeviceHost(this, engine))
        NavigationStreamHandler.register(messenger, navigation)
        ActivityStreamHandler.register(messenger, ActivityHost(lifecycleScope, engine))
        BackupApi.setUp(messenger, BackupHost(engine, requests, contentResolver))
        SyncApi.setUp(messenger, SyncHost(engine, requests))
        val analysis = AnalysisHost(lifecycleScope, engine)
        AnalysisApi.setUp(messenger, analysis)
        SmartFeaturesStreamHandler.register(messenger, analysis)
        val people = PeopleHost(lifecycleScope, engine)
        PeopleApi.setUp(messenger, people)
        PeopleStreamHandler.register(messenger, people)
        ContactsApi.setUp(messenger, ContactsHost(this, engine, requests, ::showAppSettings))
        SyncStatusStreamHandler.register(messenger, SyncStatusHost(lifecycleScope, engine))
        ExportProgressStreamHandler.register(messenger, ExportProgressHost(lifecycleScope, engine))
        BackupProgressStreamHandler.register(messenger, BackupProgressHost(lifecycleScope, engine))
        RestoreProgressStreamHandler.register(messenger, RestoreProgressHost(lifecycleScope, engine))
    }

    private fun show(intent: Intent): Boolean =
        try {
            startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        }

    private fun showAppSettings(): Boolean =
        show(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))

    override fun onDestroy() {
        requests.close()
        super.onDestroy()
    }

    private companion object {
        const val ASKED_NOTIFICATIONS = "asked_notifications"
    }
}
