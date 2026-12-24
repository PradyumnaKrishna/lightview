// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.diagnostics

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import `in`.onpy.lightview.engine.android.work.waitingJobs
import `in`.onpy.lightview.engine.system.diagnostics.Diagnostics
import `in`.onpy.lightview.engine.system.diagnostics.DiagnosticsReport
import `in`.onpy.lightview.engine.system.diagnostics.DiagnosticsReport.Companion.time
import `in`.onpy.lightview.engine.system.diagnostics.LogFile
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant

// Nothing in the report names a file or folder: free text that could hold a name is left out.
internal suspend fun diagnosticsReport(
    context: Context,
    reliability: Reliability,
    sections: Diagnostics,
    now: Instant,
    io: CoroutineDispatcher,
): String {
    val runs = reliability.recentRuns(RUNS)
    val endedByMemory = Reliability.analysisEndedByMemory(runs)
    return withContext(io) {
        DiagnosticsReport("Light View diagnostics", now)
            .section(
                "App and device",
                listOf(
                    "App: ${appVersion(context)}",
                    "Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})",
                    "Device: ${Build.MANUFACTURER} ${Build.MODEL}",
                ),
            ).let { sections.addTo(it) }
            .section(
                "Analysis",
                listOf("Last run: ${endedByMemory?.let { "ended by $it" } ?: "not ended by memory"}"),
            ).section("Jobs waiting", waitingJobs(context))
            .section(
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
