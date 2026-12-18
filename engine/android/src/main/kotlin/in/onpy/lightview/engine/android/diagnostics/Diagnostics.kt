// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.diagnostics

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import `in`.onpy.lightview.engine.android.engine
import `in`.onpy.lightview.engine.backup.sync.state.SyncStore
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.system.diagnostics.DiagnosticsReport
import `in`.onpy.lightview.engine.system.diagnostics.DiagnosticsReport.Companion.bytes
import `in`.onpy.lightview.engine.system.diagnostics.DiagnosticsReport.Companion.time
import `in`.onpy.lightview.engine.system.diagnostics.LogFile
import `in`.onpy.lightview.engine.system.health.CheckFacts
import `in`.onpy.lightview.engine.system.health.Health
import `in`.onpy.lightview.engine.system.settings.EngineSettings
import `in`.onpy.lightview.engine.system.settings.StorageUse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant

// Nothing in the report names a file or folder: free text that could hold a name is left out.
internal suspend fun diagnosticsReport(
    context: Context,
    db: CatalogDatabase,
    reliability: Reliability,
    health: Health,
    settings: EngineSettings,
    storage: StorageUse,
    previewsSince: Long,
    syncStore: SyncStore,
    now: Instant,
): String {
    val checks = health.checks()
    val runs = reliability.recentRuns(RUNS)
    val endedByMemory = Reliability.analysisEndedByMemory(runs)
    return withContext(Dispatchers.IO) {
        DiagnosticsReport("Light View diagnostics", now)
            .section(
                "App and device",
                listOf(
                    "App: ${appVersion(context)}",
                    "Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})",
                    "Device: ${Build.MANUFACTURER} ${Build.MODEL}",
                ),
            ).section(
                "Settings",
                listOf(
                    "Daily data limit: ${settings.dailyLimit.bytes?.let(::bytes) ?: "not set"}",
                    "Mobile data for: ${settings.onMobile.joinToString().ifEmpty { "nothing" }}",
                    "Previews on this phone: ${settings.previewScope}",
                    "Previews only while charging: ${settings.mastersWhileChargingOnly}",
                    "Backups only while charging: ${settings.backupsWhileChargingOnly}",
                    "Smart features only while charging: ${settings.analysisWhileChargingOnly}",
                    "Model licences accepted: ${settings.licencesAccepted.sorted().joinToString().ifEmpty { "none" }}",
                    "Downloads paused: ${settings.downloadsPaused}" +
                        (settings.pausedUntil?.let { " until ${time(it)}" } ?: ""),
                    "Original cache: ${bytes(settings.originalCacheBytes)}",
                ),
            ).catalog(db, previewsSince)
            .sync(syncStore)
            .section(
                "Storage",
                listOf(
                    "Previews (kept): ${bytes(storage.previewBytes)}",
                    "Originals (cache): ${bytes(storage.originalCacheBytes)}",
                    "Thumbnails: ${bytes(storage.thumbnailBytes)}",
                    "Kept data: ${bytes(storage.keptBytes)}",
                    "Catalog: ${bytes(storage.catalogBytes)}",
                    "Models: ${bytes(storage.modelBytes)}",
                    "Analysis: ${bytes(storage.analysisBytes)}",
                    "Other: ${bytes(storage.otherBytes)}",
                ),
            ).section(
                "Health checks",
                checks.map { check ->
                    val state = check.severity.name + if (check.ignored) ", ignored" else ""
                    val facts = check.facts?.takeIf { it !is CheckFacts.Listing }
                    "${check.kind}: $state" + (facts?.let { " ($it)" } ?: "")
                },
            ).section(
                "Analysis",
                listOf("Last run: ${endedByMemory?.let { "ended by $it" } ?: "not ended by memory"}"),
            ).section(
                "Background runs, newest first (last $RUNS)",
                runs.map { run ->
                    if (run.work == "exit") {
                        "${time(run.started_at)} process ended: ${run.trigger}" +
                            (run.detail?.let { " (${LogFile.withoutPaths(it).take(200)})" } ?: "")
                    } else {
                        val took =
                            run.finished_at?.let {
                                ", ${Duration.ofMillis(
                                    it - run.started_at,
                                ).toMinutes()} min"
                            }
                        val flags =
                            listOfNotNull(
                                run.standby_bucket?.let { "bucket $it" },
                                "exempt".takeIf { run.battery_exempt == 1L },
                                "charging".takeIf { run.charging == 1L },
                                "metered".takeIf { run.metered == 1L },
                                "foreground".takeIf { run.foreground == 1L },
                            )
                        "${time(run.started_at)} ${run.work} (${run.trigger}): ${run.outcome ?: "running or killed"}" +
                            (took ?: "") + flags.joinToString("") { ", $it" } + (run.detail?.let { "\n    $it" } ?: "")
                    }
                },
            ).toString()
    }
}

private fun appVersion(context: Context): String {
    val info =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0)
        }
    return "${info.versionName} (${info.longVersionCode})"
}

private const val RUNS = 40L
