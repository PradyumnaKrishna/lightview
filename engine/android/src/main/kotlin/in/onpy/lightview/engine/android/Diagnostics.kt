// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.diagnostics.DiagnosticsReport
import `in`.onpy.lightview.engine.diagnostics.DiagnosticsReport.Companion.bytes
import `in`.onpy.lightview.engine.diagnostics.DiagnosticsReport.Companion.time
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant

/**
 * The diagnostics report the user shares from the app: the catalog's sections
 * ([DiagnosticsReport.catalog]) plus the app and device, settings, storage, health
 * checks and recent background runs.
 *
 * Like the rest of the report, nothing here names a file or folder. Free text is
 * left out wherever it could hold a name: the listing check's folder names, the
 * shared-client check's remote names, a failed run's exception and an exit's
 * description. A stopped run keeps its stop reason, which is the engine's own words.
 */
internal suspend fun diagnosticsReport(
    context: Context,
    db: CatalogDatabase,
    reliability: Reliability,
    settings: EngineSettings,
    storage: StorageUse,
    previewsSince: Long,
    now: Instant,
): String {
    val checks = reliability.checks()
    val runs = reliability.recentRuns(RUNS)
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
                    "Daily limit: ${bytes(settings.dailyBudgetBytes)}",
                    "Mobile data: ${settings.mobileData}",
                    "Previews on this phone: ${settings.previewScope}",
                    "Previews only while charging: ${settings.mastersWhileChargingOnly}",
                    "Downloads paused: ${settings.downloadsPaused}" +
                        (settings.pausedUntil?.let { " until ${time(it)}" } ?: ""),
                    "Work in foreground: ${settings.workInForeground}",
                    "Original cache: ${bytes(settings.originalCacheBytes)}",
                ),
            ).catalog(db, previewsSince)
            .section(
                "Storage",
                listOf(
                    "Previews (kept): ${bytes(storage.previewBytes)}",
                    "Originals (cache): ${bytes(storage.originalCacheBytes)}",
                    "Thumbnails: ${bytes(storage.thumbnailBytes)}",
                    "Photo details (kept): ${bytes(storage.detailBytes)}",
                    "Catalog: ${bytes(storage.catalogBytes)}",
                    "Other: ${bytes(storage.otherBytes)}",
                ),
            ).section(
                "Health checks",
                checks.map { check ->
                    val state =
                        when (check.ok) {
                            true -> "ok"
                            false -> "needs attention"
                            null -> "can't tell"
                        }
                    val detail = check.detail.takeIf { check.kind in DETAILS_WITHOUT_NAMES && it.isNotEmpty() }
                    "${check.kind}: $state" + (detail?.let { " ($it)" } ?: "")
                },
            ).section(
                "Background runs, newest first (last $RUNS)",
                runs.map { run ->
                    if (run.work == "exit") {
                        "${time(run.started_at)} process ended: ${run.trigger}"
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
                        val reason = run.detail.takeIf { run.outcome == Reliability.Outcome.Stopped.dbValue }
                        "${time(run.started_at)} ${run.work} (${run.trigger}): ${run.outcome ?: "running or killed"}" +
                            (reason?.let { ", $it" } ?: "") + (took ?: "") + flags.joinToString("") { ", $it" }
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

/** Checks whose detail holds no names: the listing check names folders, the Drive client check remotes. */
private val DETAILS_WITHOUT_NAMES =
    setOf(HealthKind.Details, HealthKind.LastRun, HealthKind.StandbyBucket, HealthKind.Storage)

private const val RUNS = 40L
