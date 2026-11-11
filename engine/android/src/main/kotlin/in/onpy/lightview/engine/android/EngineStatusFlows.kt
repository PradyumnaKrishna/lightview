// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.content.Context
import `in`.onpy.lightview.engine.budget.DownloadBudget
import `in`.onpy.lightview.engine.library.Health
import `in`.onpy.lightview.engine.library.Library
import `in`.onpy.lightview.engine.library.LibraryStatus
import `in`.onpy.lightview.engine.library.Severity
import `in`.onpy.lightview.engine.library.StatusFacts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.withContext
import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * The engine's status as the app follows it: the status feed shared by every collector
 * ([status]), and the library's state judged from it, the device and the budget
 * ([libraryStatus]).
 */
internal class EngineStatusFlows(
    private val context: Context,
    statusFeed: StatusFeed,
    private val library: Library,
    private val drive: DriveAccess,
    private val health: Health,
    private val budget: () -> DownloadBudget,
    private val isMeteredNetwork: () -> Boolean,
    scope: CoroutineScope,
    private val clock: Clock,
) {
    /**
     * The library's state as the app shows it, judged in core ([LibraryStatus.of]) from
     * the status feed, the device and the budget: at most once a second, like [status].
     * The checks Library health counts are judged at most once a minute, the device's
     * conditions read again every [RESAMPLE].
     */
    fun libraryStatus(): Flow<LibraryStatus> {
        var changes = 0L
        var failingChecks = 0
        var checkedAt = Instant.MIN
        // The charger, the network, the budget's day and the checks are read, not watched:
        // a tick reads them again even when nothing else changes.
        val ticks =
            flow {
                while (true) {
                    emit(Unit)
                    delay(RESAMPLE.toMillis())
                }
            }
        return combine(
            status,
            // The first emission is generation 0, not a change, so a page opening loads once.
            library.changes(LIBRARY_EVERY).map { changes++ },
            drive.account,
            ticks,
        ) { s, generation, account, _ ->
            if (Duration.between(checkedAt, clock.instant()) >= CHECKS_EVERY) {
                failingChecks = health.checks().count { it.severity == Severity.NeedsYou && !it.ignored }
                checkedAt = clock.instant()
            }
            withContext(Dispatchers.IO) {
                LibraryStatus.of(
                    StatusFacts(
                        signedIn = account != null,
                        paused = s.settings.downloadsPaused,
                        storagePaused = s.storagePaused,
                        indexing = s.indexing,
                        detailsLeft = s.folders.sumOf { it.pendingMetadata },
                        downloadingPreviews = s.downloadingPreviews,
                        previewsLeft = s.folders.sumOf { it.pendingMasters },
                        thumbnailsLeft = s.folders.sumOf { it.pendingThumbnails },
                        tilesWaiting = s.folders.sumOf { it.tilesWaitingForMaster },
                        budgetLeftBytes = budget().roomToday(),
                        onCharger = context.isOnPower(),
                        chargerRequired = s.settings.mastersWhileChargingOnly,
                        onWifi = !isMeteredNetwork(),
                        mobileDataAllowed = s.settings.mobileData == MobileData.Everything,
                        lastCheck = s.folders.mapNotNull { it.lastScan?.finishedAt }.maxOrNull(),
                        nextCheck = s.nextDailyRunAt,
                        usedTodayBytes = s.downloadedTodayBytes,
                        needsOwner = failingChecks + s.unlistedFolders.toInt() + s.folders.count { it.heldMissing > 0 },
                        libraryGeneration = generation,
                        choicesGeneration = s.choicesGeneration,
                    ),
                )
            }
        }
    }

    val status: Flow<EngineStatus> =
        flow {
            // Waiting here instead of conflating holds the status queries back too: each
            // catalog flow coalesces its notifications until the next status is wanted.
            statusFeed.flow().distinctUntilChanged().collect {
                emit(it)
                delay(1_000)
            }
        }.shareIn(scope, SharingStarted.WhileSubscribed(5_000), replay = 1)

    private companion object {
        val CHECKS_EVERY: Duration = Duration.ofMinutes(1)

        /** Keeps grids from refetching too often while a pass runs. */
        val LIBRARY_EVERY: Duration = Duration.ofSeconds(3)

        val RESAMPLE: Duration = Duration.ofSeconds(30)
    }
}
