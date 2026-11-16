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
    data class Listing(val folders: List<FolderListing>) : CheckFacts

    data class Details(val oldestWaiting: Instant?, val budgetSpent: Boolean) : CheckFacts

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
) {
    val needsOwner: Int
        get() = checks.count { it.severity == Severity.NeedsYou && !it.ignored } + heldSweeps.size + unlisted.size
}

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
            gone = issues.gone().let { GroupCount(files = it.files.size, hidden = it.hidden) },
        )

    suspend fun checks(): List<Check> =
        // The device's facts cross binder and the budget reads the catalog: never on Main.
        withContext(Dispatchers.IO) {
            val facts = device()
            val silenced = ignored()
            val paused = storagePaused()
            val now = clock.instant()

            fun check(kind: CheckKind, severity: Severity, facts: CheckFacts? = null, action: CheckAction? = null) =
                Check(kind, severity, kind in silenced, facts, action)

            fun flag(kind: CheckKind, bad: Boolean, facts: CheckFacts? = null, action: CheckAction? = null) =
                check(kind, if (bad) Severity.NeedsYou else Severity.Fine, facts, action.takeIf { bad })
            buildList {
                val walks = db.runLogQueries.lastCompleteWalks().executeAsList()
                if (walks.isNotEmpty()) {
                    val due = now.minus(LISTING_DUE).toEpochMilli()
                    add(
                        flag(
                            CheckKind.Listing,
                            walks.any { (it.finished_at ?: 0) < due },
                            CheckFacts.Listing(
                                walks.map {
                                    FolderListing(
                                        it.display_name,
                                        it.finished_at?.let(Instant::ofEpochMilli),
                                    )
                                },
                            ),
                            CheckAction.IndexNow,
                        ),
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

                        budgetSpent() -> {
                            check(CheckKind.Details, Severity.Handled, CheckFacts.Details(oldest, budgetSpent = true))
                        }

                        else -> {
                            check(
                                CheckKind.Details,
                                Severity.NeedsYou,
                                CheckFacts.Details(oldest, budgetSpent = false),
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
                        facts.freeBytes < MIN_FREE_BYTES || paused != null,
                        CheckFacts.Storage(facts.freeBytes, LocalStorage.FLOOR_BYTES, paused = paused != null),
                    ),
                )
            }
        }

    companion object {
        private const val MIN_FREE_BYTES = 1_000_000_000L
        private val LISTING_DUE = Duration.ofHours(48)
        private val DETAILS_DUE = Duration.ofHours(24)
        private val RUN_DUE = Duration.ofHours(36)
    }
}
