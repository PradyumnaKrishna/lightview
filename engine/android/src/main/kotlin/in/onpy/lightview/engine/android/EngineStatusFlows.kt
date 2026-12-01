// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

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
import kotlinx.coroutines.flow.StateFlow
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
    statusFeed: StatusFeed,
    private val library: Library,
    private val drive: DriveAccess,
    private val health: Health,
    /** The network and power, as Android reports them. */
    private val phone: StateFlow<PhoneSignals.State>,
    scope: CoroutineScope,
    private val clock: Clock,
) {
    fun libraryStatus(): Flow<LibraryStatus> {
        var changes = 0L
        var peopleChanges = 0L
        var failingChecks = 0
        var checkedAt = Instant.MIN
        // The checks are read, not watched: a tick reads them again even when nothing else changes.
        val ticks =
            flow {
                while (true) {
                    emit(Unit)
                    delay(RESAMPLE.toMillis())
                }
            }
        return combine(
            status,
            // The first emission is the library as it is when collected, not a change: it
            // is generation 0, so a page opening loads once. During a pass, grids follow
            // at most once per LIBRARY_EVERY, always ending on the latest.
            combine(
                library.changes(LIBRARY_EVERY).map { changes++ },
                library.peopleChanges(LIBRARY_EVERY).map { peopleChanges++ },
            ) { library, people -> library to people },
            drive.account,
            phone,
            ticks,
        ) { s, (generation, peopleGeneration), account, phone, _ ->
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
                        network = phone.network,
                        lastCheck = s.folders.mapNotNull { it.lastScan?.finishedAt }.maxOrNull(),
                        nextCheck = s.nextDailyRunAt,
                        usedTodayBytes = s.downloadedTodayBytes,
                        needsOwner = failingChecks + s.unlistedFolders.toInt() + s.folders.count { it.heldMissing > 0 },
                        libraryGeneration = generation,
                        peopleGeneration = peopleGeneration,
                        pipeline = s.pipeline,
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
