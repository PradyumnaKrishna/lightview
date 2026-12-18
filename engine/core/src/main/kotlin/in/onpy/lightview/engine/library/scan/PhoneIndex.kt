// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.scan
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.data.db.StorageFull
import `in`.onpy.lightview.engine.library.details.MetadataProcessor
import `in`.onpy.lightview.engine.library.details.StopReason
import `in`.onpy.lightview.engine.source.PhoneSource
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.work.Activity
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
 * every folder only when that can't do (the first time, the store rebuilt, a removal beside additions,
 * a sweep that didn't finish).
 * Details are read from the files where they are, with nothing kept and no budget.
 *
 * @param details a reader that keeps nothing, made afresh for each update.
 * @param changed called after an update that changed the catalog: work derived from it is due.
 */
class PhoneIndex(
    private val database: CatalogDatabase,
    private val sourceOf: (Long) -> PhoneSource,
    private val details: () -> MetadataProcessor,
    private val clock: Clock,
    private val activity: Activity,
    private val changed: () -> Unit,
    private val storageFull: (StorageFull) -> Unit,
) {
    private val running = Mutex()

    private val busy = MutableStateFlow(false)

    /** True while a walk, a sweep or a read of details is under way, not for a look at the feed. */
    val indexing: StateFlow<Boolean> = busy.asStateFlow()

    /**
     * Brings every phone folder up to date. [keepGoing] is asked before each file; once it is false
     * the update stops, and the next one carries on where it stopped. Updates run one at a time.
     *
     * @return why a folder couldn't be read (access withdrawn, the store refusing), left for the next
     *   change; null when every folder could.
     */
    suspend fun update(keepGoing: suspend () -> Boolean = { true }): SourceError? =
        running.withLock {
            var catalogChanged = false
            var failed: SourceError? = null
            // Asked only before a folder or file is read, so a look at the feed never shows as indexing.
            val working: suspend () -> Boolean = {
                busy.value = true
                keepGoing()
            }
            try {
                for (sourceId in database.librarySourceQueries.onPhone().executeAsList()) {
                    val source = sourceOf(sourceId)
                    val scanner = Scanner(database, clock, activity = activity, sweepGuard = SweepGuard.PROBES_ONLY)
                    if (!scanner.needsWalk(sourceId)) {
                        when (val read = scanner.follow(sourceId, source)) {
                            is FeedReport.Read -> {
                                catalogChanged = catalogChanged || read.changedFiles
                                if (read.removed && sweep(scanner, sourceId, source, read)) catalogChanged = true
                            }

                            is FeedReport.Failed -> {
                                failed = failed ?: read.error
                            }

                            FeedReport.Expired, FeedReport.NoFeed -> {}
                        }
                    }
                    if (scanner.needsWalk(sourceId)) {
                        val report = scanner.scan(sourceId, source, working)
                        catalogChanged = catalogChanged || report.changedFiles
                        if (report.status == ScanStatus.Running) {
                            failed = failed ?: report.cause
                            continue
                        }
                    }
                    val read = details().process(sourceId, source, budget = null, keepGoing = working)
                    catalogChanged = catalogChanged || read.processed > 0
                    when (val stop = read.stop) {
                        is StopReason.LocalResource -> {
                            storageFull(stop.cause)
                        }

                        is StopReason.SourceUnavailable -> {
                            failed = failed ?: stop.error
                        }

                        StopReason.Done, StopReason.TimeUp, StopReason.BudgetSpent -> {}
                    }
                }
            } finally {
                busy.value = false
                if (catalogChanged) changed()
            }
            failed
        }

    /**
     * Hides what was removed by comparing every ID the store holds with the catalog. A removal that
     * came with additions may be a file moved to a new ID, which only a walk gives its old asset back.
     */
    private suspend fun sweep(scanner: Scanner, sourceId: Long, source: PhoneSource, read: FeedReport.Read): Boolean {
        val present = source.present()
        if (read.added > 0 || present == null) {
            scanner.expireFeed(sourceId)
            return false
        }
        busy.value = true
        return scanner.sweepAbsent(sourceId, source, present)
    }
}
