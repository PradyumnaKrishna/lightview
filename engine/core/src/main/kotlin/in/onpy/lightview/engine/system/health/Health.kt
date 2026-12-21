// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.system.health
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.common.Basics
import `in`.onpy.lightview.engine.common.Preference
import `in`.onpy.lightview.engine.data.db.LocalStorage
import `in`.onpy.lightview.engine.data.db.StorageFull
import `in`.onpy.lightview.engine.library.scan.Scanner
import `in`.onpy.lightview.engine.library.scan.folderWalks
import `in`.onpy.lightview.engine.source.budget.DownloadBudget
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant

/** What the phone reports now about how it treats background work. */
fun interface PhoneFacts {
    fun facts(): DeviceFacts
}

/** @property samsung Samsung puts unused apps to sleep, which no API reveals. */
data class DeviceFacts(
    val batteryExempt: Boolean,
    val rationed: Boolean,
    val bucket: StandbyBucket,
    val powerSave: Boolean,
    val backgroundRestricted: Boolean,
    val samsung: Boolean,
    val freeBytes: Long,
)

enum class StandbyBucket { Active, WorkingSet, Frequent, Rare, Restricted, Other }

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
 * Judged from durable facts only, never from whether a job "succeeded". Ignoring one is
 * per phone: it stays in settings, out of choices, sync and backups.
 */
data class Check(
    val kind: CheckKind,
    val severity: Severity,
    val ignored: Boolean,
    val facts: CheckFacts?,
    val action: CheckAction?,
)

sealed interface CheckFacts {
    /** [paused]: late only because background activity is paused, which resuming ends. */
    data class Listing(val folders: List<FolderListing>, val paused: Boolean = false) : CheckFacts

    data class Details(val oldestWaiting: Instant?, val budgetSpent: Boolean, val paused: Boolean = false) : CheckFacts

    data class LastRun(val at: Instant?) : CheckFacts

    data class Standby(val bucket: StandbyBucket) : CheckFacts

    /** [paused] can hold above [floorBytes]: a write that failed also pauses a pass. */
    data class Storage(val freeBytes: Long, val floorBytes: Long, val paused: Boolean) : CheckFacts
}

data class FolderListing(val name: String, val finishedAt: Instant?)

data class HeldSweep(val folderId: Long, val name: String, val missing: Long)

data class HealthReport(
    val checks: List<Check>,
    val heldSweeps: List<HeldSweep>,
    val unlisted: List<UnlistedFolder>,
    val groups: Map<ProblemGroup, GroupCount>,
    val gone: GroupCount,
)

internal data class HealthSettings(val ignored: Set<CheckKind>, val paused: Boolean)

class Health internal constructor(
    private val db: CatalogDatabase,
    private val issues: Issues,
    private val phone: PhoneFacts,
    private val budget: DownloadBudget,
    private val storagePaused: StateFlow<StorageFull?>,
    /** Its ignored checks, written by [ignore], and the pause, read. */
    private val prefs: Preference<HealthSettings>,
    private val basics: Basics,
) {
    suspend fun report(): HealthReport =
        HealthReport(
            checks = checks(),
            heldSweeps =
                withContext(basics.io) {
                    db.librarySourceQueries.folderStatus().executeAsList().mapNotNull { f ->
                        f.held_missing?.let { HeldSweep(f.id, f.display_name, it) }
                    }
                },
            unlisted = issues.folders(),
            groups = issues.counts(),
            gone = issues.goneCounts(),
        )

    suspend fun checks(): List<Check> =
        // The device's facts cross binder and the budget reads the catalog: never on Main.
        withContext(basics.io) {
            val facts = phone.facts()
            val settings = prefs.value
            val storageFull = storagePaused.value
            val now = basics.clock.instant()

            fun check(kind: CheckKind, severity: Severity, facts: CheckFacts? = null, action: CheckAction? = null) =
                Check(kind, severity, kind in settings.ignored, facts, action)

            fun flag(kind: CheckKind, bad: Boolean, facts: CheckFacts? = null, action: CheckAction? = null) =
                check(kind, if (bad) Severity.NeedsYou else Severity.Fine, facts, action.takeIf { bad })

            // Late only for the pause: handled, keeping the action, which runs through it.
            fun late(kind: CheckKind, facts: CheckFacts, action: CheckAction) =
                check(kind, if (settings.paused) Severity.Handled else Severity.NeedsYou, facts, action)
            buildList {
                val walks = db.runLogQueries.folderWalks()
                if (walks.isNotEmpty()) {
                    val listing = CheckFacts.Listing(walks.map { FolderListing(it.folder, it.finished) })
                    add(
                        if (walks.any { it.late(now, Scanner.LATE_AFTER) }) {
                            late(CheckKind.Listing, listing.copy(paused = settings.paused), CheckAction.IndexNow)
                        } else {
                            check(CheckKind.Listing, Severity.Fine, listing)
                        },
                    )
                }
                val oldest =
                    db.runLogQueries
                        .oldestPendingMetadata()
                        .executeAsOne()
                        .since
                        ?.let(Instant::ofEpochMilli)
                add(
                    when {
                        oldest == null || oldest > now.minus(DETAILS_DUE) -> {
                            check(CheckKind.Details, Severity.Fine, CheckFacts.Details(oldest, budgetSpent = false))
                        }

                        budget.roomToday() == 0L -> {
                            check(CheckKind.Details, Severity.Handled, CheckFacts.Details(oldest, budgetSpent = true))
                        }

                        else -> {
                            late(
                                CheckKind.Details,
                                CheckFacts.Details(oldest, budgetSpent = false, paused = settings.paused),
                                CheckAction.ReadNow,
                            )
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
                        CheckFacts.LastRun(lastRun?.let(Instant::ofEpochMilli)),
                        CheckAction.IndexNow,
                    ),
                )
                add(flag(CheckKind.BatteryExempt, !facts.batteryExempt, action = CheckAction.Allow))
                add(
                    flag(
                        CheckKind.StandbyBucket,
                        facts.rationed,
                        CheckFacts.Standby(facts.bucket),
                        CheckAction.OpenSettings,
                    ),
                )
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
                        facts.freeBytes < MIN_FREE_BYTES || storageFull != null,
                        CheckFacts.Storage(facts.freeBytes, LocalStorage.FLOOR_BYTES, paused = storageFull != null),
                    ),
                )
            }
        }

    /** Per phone: kept in the settings, never in choices, sync or backups. */
    suspend fun ignore(kind: CheckKind, ignored: Boolean) {
        prefs.update { it.copy(ignored = if (ignored) it.ignored + kind else it.ignored - kind) }
    }

    companion object {
        private const val MIN_FREE_BYTES = 1_000_000_000L
        private val DETAILS_DUE = Duration.ofHours(24)
        private val RUN_DUE = Duration.ofHours(36)
    }
}
