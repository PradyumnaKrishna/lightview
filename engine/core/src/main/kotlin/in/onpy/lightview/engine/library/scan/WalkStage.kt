// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.scan

import `in`.onpy.lightview.engine.data.db.ScanStatus
import `in`.onpy.lightview.engine.library.LibraryWork
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.work.Pipeline
import `in`.onpy.lightview.engine.work.PipelineRequests
import `in`.onpy.lightview.engine.work.StageId
import `in`.onpy.lightview.engine.work.WorkRequests
import java.time.Clock
import java.time.Instant

/**
 * In the app's run a walk due by age waits; [later] then makes the app's leaving queue a
 * background run. Change feeds count as no folder to walk, so the status doesn't call them indexing.
 */
internal class WalkStage(
    private val library: LibraryWork,
    private val scanner: Scanner,
    private val feed: Feed,
    private val requests: PipelineRequests,
    private val work: WorkRequests,
    private val clock: Clock,
    private val walked: (changed: Boolean) -> Unit,
) : Pipeline.Stage {
    override val id = StageId.Walk

    private fun due(background: Boolean = !work.appRun(id)): List<Long> {
        val since = requests.get().walkSince?.toEpochMilli()
        return library.remote().filter { scanner.needsWalk(it, since, background) }
    }

    private fun feeds(walks: List<Long>): List<Long> = library.remote().filter { it !in walks && feed.due(it) }

    override suspend fun pending(): Pipeline.Pending? {
        val walks = due()
        return if (walks.isNotEmpty() || feeds(walks).isNotEmpty()) Pipeline.Pending(walks.size) else null
    }

    override suspend fun later(): Instant? {
        val held = work.appRun(id) && due(background = true).size > due(background = false).size
        return if (held) clock.instant() else null
    }

    override suspend fun slice(keepGoing: () -> Boolean): Pipeline.Slice {
        val asked = requests.get().walkSince
        val due = due()
        var failed: SourceError? = null
        var changed = false
        for (sourceId in feeds(due)) {
            if (!keepGoing()) return Pipeline.Slice.More
            when (val report = feed.follow(sourceId, library.source(sourceId))) {
                is FeedReport.Read -> {
                    changed = changed || report.changedFiles
                }

                is FeedReport.Failed -> {
                    failed = report.error
                }

                // A walk is due, which the next look finds.
                FeedReport.Expired, FeedReport.NoFeed -> {}
            }
        }
        for (sourceId in due) {
            if (!keepGoing()) return Pipeline.Slice.More
            if (!library.present(sourceId)) continue
            val report = scanner.scan(sourceId, library.source(sourceId)) { library.goOn(keepGoing) }
            changed = changed || report.changedFiles
            if (report.status == ScanStatus.Running) {
                // Stopped by keepGoing: the walk resumes where it stopped.
                if (report.cause == null) return Pipeline.Slice.More
                failed = report.cause
            }
        }
        // Before the clear, which throws when the asks can't be written.
        walked(changed)
        // Every folder asked for was walked, or failed in a way its folder shows.
        if (asked != null) requests.update { if (it.walkSince == asked) it.copy(walkSince = null) else it }
        return library.ended(id, failed)
    }
}
