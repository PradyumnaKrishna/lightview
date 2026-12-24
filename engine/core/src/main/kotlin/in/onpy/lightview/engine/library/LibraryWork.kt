// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.db.PipelineCounts
import `in`.onpy.lightview.engine.data.db.Memo
import `in`.onpy.lightview.engine.data.db.StorageFull
import `in`.onpy.lightview.engine.data.db.TableChanges
import `in`.onpy.lightview.engine.library.connections.Sources
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.work.OwnerReadGate
import `in`.onpy.lightview.engine.work.Pipeline
import `in`.onpy.lightview.engine.work.StageId
import `in`.onpy.lightview.engine.work.StopReason
import `in`.onpy.lightview.engine.work.Wait
import `in`.onpy.lightview.engine.work.budget.DownloadBudget
import java.time.Clock

/** What the library's stages share: the folders in the cloud, what is left, how a slice ends. Blocks: call on IO. */
internal class LibraryWork(
    private val database: CatalogDatabase,
    private val sources: Sources,
    private val gate: OwnerReadGate,
    val budget: DownloadBudget,
    private val clock: Clock,
    val previewsSince: () -> Long,
    private val storagePaused: (StorageFull) -> Unit,
) {
    fun remote(): List<Long> =
        database.librarySourceQueries
            .all()
            .executeAsList()
            .filter { it.on_phone == 0L }
            .map { it.id }

    private val catalogChanges =
        TableChanges(database.workQueries.pipelineCounts(0, 0), database.workQueries.workableDetailKeys(0))

    /** Also stale once a detail's backoff ends, as that file is due again. */
    private val counts =
        Memo<Pair<Long, Long>, PipelineCounts>(
            stale = { c -> c.details_retry_at?.let { clock.millis() >= it } ?: false },
        ) { (_, since) ->
            database.workQueries.pipelineCounts(now = clock.millis(), since = since).executeAsOne()
        }

    /** Asked at every step, so memoised. */
    fun counts(): PipelineCounts = counts[catalogChanges.count to previewsSince()]

    private val detailsLeftMemo =
        Memo<Triple<Long, Long?, Set<String>>, Int> { (_, _, leave) ->
            val due = counts().details.toInt()
            if (due == 0 || leave.isEmpty()) {
                due
            } else {
                database.workQueries
                    .workableDetailKeys(clock.millis())
                    .executeAsList()
                    .count { it !in leave }
            }
        }

    fun detailsLeft(leave: Set<String>): Int =
        detailsLeftMemo[Triple(catalogChanges.count, counts().details_retry_at, leave)]

    /** A folder may be removed while a slice runs; removing it does not wait for the slice. */
    fun present(sourceId: Long) = database.librarySourceQueries.byId(sourceId).executeAsOneOrNull() != null

    fun source(sourceId: Long): MediaSource = sources.of(sourceId)

    /** Waits while the user's own reads run, then asks [keepGoing], so background reads yield to them. */
    suspend fun goOn(keepGoing: () -> Boolean): Boolean {
        gate.awaitIdle()
        return keepGoing()
    }

    /** A folder whose source fails doesn't stop the others; time, the budget or full storage end the slice. */
    suspend fun slice(
        stage: StageId,
        pass: suspend (sourceId: Long, source: MediaSource) -> StopReason,
    ): Pipeline.Slice {
        var failed: SourceError? = null
        for (sourceId in remote()) {
            when (val stop = pass(sourceId, source(sourceId))) {
                StopReason.Done -> {}

                StopReason.TimeUp -> {
                    return Pipeline.Slice.More
                }

                StopReason.BudgetSpent -> {
                    return Pipeline.Slice.Waiting(Wait.DailyLimit(budget.resetsAt()))
                }

                is StopReason.LocalResource -> {
                    return storageFull(stop.cause)
                }

                is StopReason.SourceUnavailable -> {
                    failed = stop.error
                }
            }
        }
        return ended(stage, failed)
    }

    /** The note, such as "walk: AuthExpired", is kept in the run log. */
    fun ended(stage: StageId, failed: SourceError?): Pipeline.Slice =
        failed?.let { Pipeline.Slice.Problem(it.mayPassOnItsOwn, "${stage.name.lowercase()}: ${it.name}") }
            ?: Pipeline.Slice.Done

    fun storageFull(cause: StorageFull): Pipeline.Slice {
        storagePaused(cause)
        return Pipeline.Slice.Waiting(Wait.StorageLow)
    }
}

/** Lost access, an expired sign-in or a missing crypt config waits for the user, so retrying it would only spend battery. */
private val SourceError.mayPassOnItsOwn: Boolean
    get() = this !in setOf(SourceError.PermissionRevoked, SourceError.AuthExpired, SourceError.KeyMismatch)
