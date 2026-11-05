// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.io.LocalStorage
import `in`.onpy.lightview.engine.io.StorageFull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Locale

/**
 * What the phone says about background work, read by the Android adapter at each report.
 *
 * @property rationed the standby bucket allows little background work (rare, restricted).
 * @property bucket the bucket in words, for the check's detail.
 * @property samsung Samsung puts unused apps to sleep, which no API reveals.
 */
data class DeviceFacts(
    val batteryExempt: Boolean,
    val rationed: Boolean,
    val bucket: String,
    val powerSave: Boolean,
    val backgroundRestricted: Boolean,
    val samsung: Boolean,
    val freeBytes: Long,
)

enum class Severity {
    Fine,

    Handled,

    NeedsYou,

    CantFixHere,

    Unknown,
}

enum class CheckAction { Allow, OpenSettings, IndexNow, ReadNow }

enum class CheckKind {
    Listing,

    Details,

    LastRun,
    BatteryExempt,

    StandbyBucket,
    PowerSave,
    BackgroundRestricted,
    SamsungSleeping,

    Storage,
}

/**
 * One check, judged from durable facts only, never from whether a job "succeeded".
 * Ignoring one belongs to this phone: it stays in settings, out of choices, sync and
 * backups.
 *
 * @property detail the engine's words on it, until typed reasons come with E7.
 */
data class Check(
    val kind: CheckKind,
    val severity: Severity,
    val ignored: Boolean,
    val detail: String?,
    val action: CheckAction?,
)

data class HeldSweep(val folderId: Long, val name: String, val missing: Long)

data class HealthReport(
    val checks: List<Check>,
    val heldSweeps: List<HeldSweep>,
    val unlisted: List<UnlistedFolder>,
    val groups: Map<ProblemGroup, GroupCount>,
) {
    val needsOwner: Int
        get() = checks.count { it.severity == Severity.NeedsYou && !it.ignored } + heldSweeps.size + unlisted.size
}

/**
 * Library health: the background checks, held sweeps, folders that
 * couldn't be listed and problem files, judged in one place for the app and diagnostics.
 *
 * @param device the phone's facts, read at each report.
 * @param budgetSpent today's download limit is used up, so details wait for tomorrow.
 * @param storagePaused why the latest pass paused for storage; null when it did not.
 * @param ignored checks the user silenced (settings).
 */
class Health(
    private val db: CatalogDatabase,
    private val issues: Issues,
    private val device: () -> DeviceFacts,
    private val budgetSpent: suspend () -> Boolean,
    private val storagePaused: () -> StorageFull?,
    private val ignored: suspend () -> Set<CheckKind>,
    private val clock: Clock,
) {
    suspend fun report(): HealthReport =
        HealthReport(
            checks = checks(),
            heldSweeps =
                withContext(Dispatchers.IO) {
                    db.librarySourceQueries.folderStatus().executeAsList().mapNotNull { f ->
                        f.held_missing?.let { HeldSweep(f.id, f.display_name, it) }
                    }
                },
            unlisted = issues.folders(),
            groups = issues.counts(),
        )

    suspend fun checks(): List<Check> =
        // The device's facts cross binder and the budget reads the catalog: never on Main.
        withContext(Dispatchers.IO) {
            val facts = device()
            val silenced = ignored()
            val paused = storagePaused()
            val now = clock.instant()

            fun check(kind: CheckKind, severity: Severity, detail: String? = null, action: CheckAction? = null) =
                Check(kind, severity, kind in silenced, detail, action)

            fun flag(kind: CheckKind, bad: Boolean, detail: String? = null, action: CheckAction? = null) =
                check(kind, if (bad) Severity.NeedsYou else Severity.Fine, detail, action.takeIf { bad })
            buildList {
                val walks = db.runLogQueries.lastCompleteWalks().executeAsList()
                if (walks.isNotEmpty()) {
                    val due = now.minus(LISTING_DUE).toEpochMilli()
                    add(
                        flag(
                            CheckKind.Listing,
                            walks.any { (it.finished_at ?: 0) < due },
                            walks.joinToString("\n") { "${it.display_name}: ${ago(it.finished_at, now) ?: "never"}" },
                            CheckAction.IndexNow,
                        ),
                    )
                }
                val oldest =
                    db.runLogQueries
                        .oldestPendingMetadata()
                        .executeAsOne()
                        .since
                val waiting = oldest?.let { "Waiting since ${ago(it, now)}" }
                add(
                    when {
                        oldest == null -> {
                            check(CheckKind.Details, Severity.Fine, "Every file's details are read")
                        }

                        oldest >
                            now
                                .minus(
                                    DETAILS_DUE,
                                ).toEpochMilli()
                        -> {
                            check(CheckKind.Details, Severity.Fine, waiting)
                        }

                        budgetSpent() -> {
                            check(
                                CheckKind.Details,
                                Severity.Handled,
                                "$waiting; today's download limit is used up",
                            )
                        }

                        else -> {
                            check(CheckKind.Details, Severity.NeedsYou, waiting, CheckAction.ReadNow)
                        }
                    },
                )
                val lastRun =
                    db.runLogQueries
                        .lastFinishedRun()
                        .executeAsOne()
                        .at
                add(
                    flag(
                        CheckKind.LastRun,
                        lastRun == null || lastRun <= now.minus(RUN_DUE).toEpochMilli(),
                        ago(lastRun, now)?.let { "Last finished $it" } ?: "No background run has finished yet",
                        CheckAction.IndexNow,
                    ),
                )
                add(flag(CheckKind.BatteryExempt, !facts.batteryExempt, action = CheckAction.Allow))
                add(flag(CheckKind.StandbyBucket, facts.rationed, facts.bucket, CheckAction.OpenSettings))
                add(check(CheckKind.PowerSave, if (facts.powerSave) Severity.CantFixHere else Severity.Fine))
                add(flag(CheckKind.BackgroundRestricted, facts.backgroundRestricted, action = CheckAction.OpenSettings))
                if (facts.samsung) {
                    add(
                        check(CheckKind.SamsungSleeping, Severity.Unknown, action = CheckAction.OpenSettings),
                    )
                }
                add(
                    flag(
                        CheckKind.Storage,
                        facts.freeBytes < MIN_FREE_BYTES || paused != null,
                        if (paused == null && facts.freeBytes >= LocalStorage.FLOOR_BYTES) {
                            // Tenths: under the 1 GB the check asks for, whole gigabytes would say 0.
                            "${"%.1f".format(Locale.ROOT, facts.freeBytes / 1e9)} GB free"
                        } else {
                            // Below the floor, the next pass would pause too.
                            "${facts.freeBytes / 1_000_000} MB free. Background work is paused until " +
                                "${LocalStorage.FLOOR_BYTES / 1_000_000} MB are free, then resumes on its own; " +
                                "nothing kept is deleted to make room." + (paused?.let { "\n${it.detail}" } ?: "")
                        },
                    ),
                )
            }
        }

    /** "3 h ago", "2 d ago"; null for null. */
    private fun ago(millis: Long?, now: Instant): String? {
        val elapsed = Duration.between(Instant.ofEpochMilli(millis ?: return null), now)
        return when {
            elapsed.toMinutes() < 1 -> "just now"
            elapsed.toHours() < 1 -> "${elapsed.toMinutes()} min ago"
            elapsed.toDays() < 1 -> "${elapsed.toHours()} h ago"
            else -> "${elapsed.toDays()} d ago"
        }
    }

    companion object {
        private const val MIN_FREE_BYTES = 1_000_000_000L
        private val LISTING_DUE = Duration.ofHours(48)
        private val DETAILS_DUE = Duration.ofHours(24)
        private val RUN_DUE = Duration.ofHours(36)
    }
}
