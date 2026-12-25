// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.system.status

import `in`.onpy.lightview.engine.browse.timeline.Timeline
import `in`.onpy.lightview.engine.common.Basics
import `in`.onpy.lightview.engine.library.connections.Accounts
import `in`.onpy.lightview.engine.source.FolderKind
import `in`.onpy.lightview.engine.system.health.Health
import `in`.onpy.lightview.engine.system.health.Severity
import `in`.onpy.lightview.engine.work.NetworkClass
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant

/** @param network may emit on any change of the phone's state, not only the network's. */
class Status internal constructor(
    private val feed: StatusFeed,
    private val timeline: Timeline,
    private val accounts: Accounts,
    private val health: Health,
    private val network: Flow<NetworkClass>,
    scope: CoroutineScope,
    private val basics: Basics,
) {
    /** Shared among collectors, at most once a second. */
    val flow: Flow<EngineStatus> =
        pace(feed.changes(), feed::read)
            .shareIn(scope, SharingStarted.WhileSubscribed(5_000), replay = 1)

    /**
     * Each call is its own stream, whose generation counts the library's changes since the call, collected or
     * not: whoever collects it again after a pause learns that something changed meanwhile.
     */
    fun library(): Flow<LibraryStatus> {
        val opened = timeline.generation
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
            flow,
            timeline.changes(LIBRARY_EVERY).map { it - opened },
            accounts.signedIn,
            network,
            ticks,
        ) { s, generation, _, network, _ ->
            if (Duration.between(checkedAt, basics.clock.instant()) >= CHECKS_EVERY) {
                failingChecks = health.checks().count { it.severity == Severity.NeedsYou && !it.ignored }
                checkedAt = basics.clock.instant()
            }
            val (phone, drive) = s.folders.partition { FolderKind.of(it.kind) == FolderKind.Phone }
            LibraryStatus.of(
                StatusFacts(
                    signedIn = !accounts.allSignedOut(),
                    driveFolders = drive.isNotEmpty(),
                    paused = s.settings.work.downloadsPaused,
                    storagePaused = s.storagePaused,
                    indexing = s.indexing,
                    detailsLeft = s.folders.sumOf { it.pendingMetadata },
                    downloadingPreviews = s.downloadingPreviews,
                    previewsLeft = s.folders.sumOf { it.pendingMasters },
                    thumbnailsLeft = s.folders.sumOf { it.pendingThumbnails },
                    tilesWaiting = s.folders.sumOf { it.tilesWaitingForMaster },
                    network = network,
                    lastCheck = s.folders.mapNotNull { it.lastScan?.finishedAt }.maxOrNull(),
                    nextCheck = s.nextDailyRunAt,
                    usedTodayBytes = s.downloadedTodayBytes,
                    needsOwner = failingChecks + s.unlistedFolders.toInt() + s.folders.count { it.heldMissing > 0 },
                    libraryGeneration = generation,
                    pipeline = s.pipeline,
                    phoneIndexing = s.phoneIndexing,
                    phoneDetailsLeft = phone.sumOf { it.pendingMetadata },
                ),
            )
            // Read at once by whoever comes back, maybe from settling one.
        }.onStart { checkedAt = Instant.MIN }
    }

    /** Read directly, so current right after a change, unlike [flow]. */
    suspend fun folders(): List<FolderStatus> = withContext(basics.io) { feed.folders() }

    internal companion object {
        val CHECKS_EVERY: Duration = Duration.ofMinutes(1)

        /** Keeps grids from refetching too often while a pass runs. */
        val LIBRARY_EVERY: Duration = Duration.ofSeconds(3)

        val RESAMPLE: Duration = Duration.ofSeconds(30)

        /**
         * Reads on each conflated trigger and waits after every read, even an unchanged one, so
         * rapid table writes collapse into one read per interval instead of queueing stale queries.
         */
        fun <I, T> pace(triggers: Flow<I>, read: suspend (I) -> T, everyMs: Long = 1_000): Flow<T> =
            flow {
                triggers.collect {
                    emit(read(it))
                    delay(everyMs)
                }
            }.distinctUntilChanged()
    }
}
