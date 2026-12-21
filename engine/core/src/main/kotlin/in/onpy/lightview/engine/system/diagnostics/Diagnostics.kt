// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.system.diagnostics

import `in`.onpy.lightview.engine.backup.sync.state.SyncStore
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.common.Basics
import `in`.onpy.lightview.engine.system.diagnostics.DiagnosticsReport.Companion.bytes
import `in`.onpy.lightview.engine.system.diagnostics.DiagnosticsReport.Companion.time
import `in`.onpy.lightview.engine.system.health.CheckFacts
import `in`.onpy.lightview.engine.system.health.Health
import `in`.onpy.lightview.engine.system.settings.PhoneStorage
import `in`.onpy.lightview.engine.system.settings.Settings
import kotlinx.coroutines.withContext

/** The engine's sections of the report: its settings, the catalog, sync, storage and the health checks. */
class Diagnostics internal constructor(
    private val db: CatalogDatabase,
    private val settings: Settings,
    private val syncStore: SyncStore,
    private val storage: PhoneStorage,
    private val health: Health,
    private val basics: Basics,
) {
    /** Appends them in the order the report has always had them. */
    suspend fun addTo(report: DiagnosticsReport): DiagnosticsReport {
        val current = settings.value
        val use = storage.use()
        val checks = health.checks()
        val licences = current.smart.licencesAccepted
        return withContext(basics.io) {
            report
                .section(
                    "Settings",
                    listOf(
                        "Daily data limit: ${current.dailyLimit.bytes?.let(::bytes) ?: "not set"}",
                        "Mobile data for: ${current.work.onMobile.joinToString().ifEmpty { "nothing" }}",
                        "Previews on this phone: ${current.previewScope}",
                        "Previews only while charging: ${current.work.mastersWhileChargingOnly}",
                        "Backups only while charging: ${current.work.backupsWhileChargingOnly}",
                        "Smart features only while charging: ${current.work.analysisWhileChargingOnly}",
                        "Model licences accepted: ${licences.sorted().joinToString().ifEmpty { "none" }}",
                        "Downloads paused: ${current.work.downloadsPaused}" +
                            (current.work.pausedUntil?.let { " until ${time(it)}" } ?: ""),
                        "Original cache: ${bytes(current.originalCacheBytes)}",
                    ),
                ).catalog(db, settings.previewsSince(current))
                .sync(syncStore)
                .section(
                    "Storage",
                    listOf(
                        "Previews (kept): ${bytes(use.previewBytes)}",
                        "Originals (cache): ${bytes(use.originalCacheBytes)}",
                        "Thumbnails: ${bytes(use.thumbnailBytes)}",
                        "Kept data: ${bytes(use.keptBytes)}",
                        "Catalog: ${bytes(use.catalogBytes)}",
                        "Models: ${bytes(use.modelBytes)}",
                        "Analysis: ${bytes(use.analysisBytes)}",
                        "Other: ${bytes(use.otherBytes)}",
                    ),
                ).section(
                    "Health checks",
                    checks.map { check ->
                        val state = check.severity.name + if (check.ignored) ", ignored" else ""
                        val facts = check.facts?.takeIf { it !is CheckFacts.Listing }
                        "${check.kind}: $state" + (facts?.let { " ($it)" } ?: "")
                    },
                )
        }
    }
}
