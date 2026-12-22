// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.scan
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.data.db.ScanStatus
import `in`.onpy.lightview.engine.data.db.StorageFull
import `in`.onpy.lightview.engine.library.connections.Sources
import `in`.onpy.lightview.engine.library.details.MetadataProcessor
import `in`.onpy.lightview.engine.source.PhoneAccess
import `in`.onpy.lightview.engine.source.PhoneSource
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.work.Activity
import `in`.onpy.lightview.engine.work.OwnerReadGate
import `in`.onpy.lightview.engine.work.StopReason
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Clock

/**
 * Keeps the catalog's copy of the phone's own photos in step with Android's media store, apart from
 * the pipeline: it downloads nothing and costs little, so it runs as soon as the store changes, whatever
 * the network, battery or pause, and never waits for Drive's work or analysis, nor holds them.
 *
 * It follows the store's generations; a removal, which they can't name, is found by comparing every
 * ID the store holds with the catalog, and each file missing is probed before it is hidden. It walks
 * every folder the first time, when the store was rebuilt or a removal came beside additions, when a
 * sweep didn't finish, and once a day as a Drive folder is.
 * Details are read from the files where they are, with nothing kept and no budget. Before each file it
 * yields to the reads the user waits for ([gate]).
 *
 * @param details a reader that keeps nothing.
 */
class PhoneIndex internal constructor(
    private val database: CatalogDatabase,
    private val sources: Sources,
    private val details: MetadataProcessor,
    private val clock: Clock,
    private val activity: Activity,
    private val gate: OwnerReadGate,
    private val effects: Effects,
) {
    internal interface Effects {
        /**
         * After an update that changed the catalog, or found photo access back: work derived from it is
         * due. [firstRead] when the update walked a phone folder for the first time.
         */
        fun changed(firstRead: Boolean)

        fun storageFull(cause: StorageFull)
    }

    private val scanner = Scanner(database, clock, activity = activity, sweepGuard = SweepGuard.PROBES_ONLY)
    private val feed = Feed(database, clock)
    private val sweep = Sweep(database, clock)

    private val running = Mutex()

    /** The access the last update saw; null before this process's first. */
    private var access: PhoneAccess? = null

    private val busy = MutableStateFlow(false)

    /** True while a walk, a sweep or a read of details is under way, not for a look at the feed. */
    val indexing: StateFlow<Boolean> = busy.asStateFlow()

    /**
     * Brings every phone folder up to date. [keepGoing] is asked before each file; once it is false
     * the update stops, and the next one carries on where it stopped. Updates run one at a time.
     *
     * @return why a folder couldn't be read, left for the next change; null when every folder could.
     *   [SourceError.PermissionRevoked] only when the app can't see the phone's photos at all: a file
     *   refused while it sees some of them is [SourceError.Unavailable].
     */
    suspend fun update(reselected: Boolean = false, keepGoing: suspend () -> Boolean = { true }): SourceError? =
        running.withLock {
            var catalogChanged = false
            var firstRead = false
            var failed: SourceError? = null
            // Asked only before a folder or file is read, so a look at the feed never shows as indexing.
            val working: suspend () -> Boolean = {
                busy.value = true
                gate.awaitIdle()
                keepGoing()
            }
            try {
                for (sourceId in database.librarySourceQueries.onPhone().executeAsList()) {
                    val source = sources.phone()
                    val now = source.access
                    val expanded = now == PhoneAccess.Full && access != PhoneAccess.Full
                    if (expanded) {
                        // Originals deferred while they couldn't be read are due at once, not after their backoff.
                        database.workQueries.dropDeferredPhoneAnalysis()
                        catalogChanged = true
                    }
                    // Newly granted or reselected older photos keep their old generation; force a walk to see them.
                    if (reselected || (expanded && access != null)) {
                        database.scanRunQueries.feedRead(
                            cursor = null,
                            now = clock.millis(),
                            sourceId = sourceId,
                        )
                    }
                    access = now
                    if (now == PhoneAccess.None) return@withLock SourceError.PermissionRevoked
                    if (!scanner.needsWalk(sourceId)) {
                        when (val read = feed.follow(sourceId, source)) {
                            is FeedReport.Read -> {
                                catalogChanged = catalogChanged || read.changedFiles
                                if (read.removed && sweep(sourceId, source, read)) catalogChanged = true
                            }

                            is FeedReport.Failed -> {
                                failed = failed ?: read.error
                            }

                            FeedReport.Expired, FeedReport.NoFeed -> {}
                        }
                    }
                    if (scanner.needsWalk(sourceId)) {
                        firstRead = firstRead || database.scanRunQueries.latest(sourceId).executeAsOneOrNull() == null
                        val report = scanner.scan(sourceId, source, working)
                        catalogChanged = catalogChanged || report.changedFiles
                        if (report.status == ScanStatus.Running) {
                            failed = failed ?: report.cause
                            continue
                        }
                    }
                    val read = details.process(sourceId, source, budget = null, keepGoing = working)
                    catalogChanged = catalogChanged || read.processed > 0
                    when (val stop = read.stop) {
                        is StopReason.LocalResource -> {
                            effects.storageFull(stop.cause)
                        }

                        is StopReason.SourceUnavailable -> {
                            failed = failed ?: stop.error
                        }

                        StopReason.Done, StopReason.TimeUp, StopReason.BudgetSpent -> {}
                    }
                }
            } finally {
                busy.value = false
                if (catalogChanged) effects.changed(firstRead)
            }
            if (failed == SourceError.PermissionRevoked) SourceError.Unavailable else failed
        }

    fun hasPhone(): Boolean =
        database.librarySourceQueries
            .all()
            .executeAsList()
            .any { it.on_phone != 0L }

    /**
     * Hides what was removed by comparing every ID the store holds with the catalog. A removal that
     * came with additions may be a file moved to a new ID, which only a walk gives its old asset back.
     */
    private suspend fun sweep(sourceId: Long, source: PhoneSource, read: FeedReport.Read): Boolean {
        val present = source.present()
        if (read.added > 0 || present == null) {
            feed.expire(sourceId)
            return false
        }
        busy.value = true
        return sweep.absent(sourceId, source, present)
    }
}
