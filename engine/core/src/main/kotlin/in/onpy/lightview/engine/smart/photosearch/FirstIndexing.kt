// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.photosearch

import `in`.onpy.lightview.engine.models.AnalysisKind
import `in`.onpy.lightview.engine.smart.analysis.Analysis
import `in`.onpy.lightview.engine.smart.analysis.AnalysisCounts
import `in`.onpy.lightview.engine.smart.analysis.PassCount
import `in`.onpy.lightview.engine.smart.analysis.PassId
import `in`.onpy.lightview.engine.smart.analysis.Progress
import `in`.onpy.lightview.engine.smart.derived.ImageVectorStore
import kotlinx.coroutines.flow.Flow

/**
 * Photo search's first look at the whole library. Until it is over a search compares no pictures: results from the
 * part looked at so far would pass for all there are. Once over it stays over, however many photos come later, until
 * Photo search is removed. Blocks on the databases: call on IO.
 *
 * @param coming photos analysis can't see yet: their details or preview are still to come, or their folder was never
 *   listed. 0 once the library has no more to give.
 */
internal class FirstIndexing(
    private val images: ImageVectorStore,
    private val counts: AnalysisCounts,
    private val coming: () -> Int,
) {
    fun over(): Boolean = images.covered || (coming() == 0 && counts.triedAll(PassId.Image) && images.cover())

    /** Photos the image pass has still to encode: a query over the library, so asked once a search. */
    fun left(): Int = counts.left(PassId.Image)

    /** Each kind's first pass; the pictures' counts what is [coming] too, or it would seem done between downloads. */
    fun progress(): Flow<Map<AnalysisKind, Progress>> =
        counts.changes { now ->
            AnalysisKind.entries.associateWith { kind ->
                if (kind == AnalysisKind.Image) pictures(now) else Analysis.progress(now, kind)
            }
        }

    private fun pictures(now: Map<PassId, PassCount>): Progress {
        if (over()) return Analysis.progress(now, AnalysisKind.Image).copy(firstPassDone = true)
        val (left, done) = now[PassId.Image] ?: PassCount(0, 0)
        val ahead = left + coming()
        return Progress(ahead, ahead + done, firstPassDone = false)
    }
}
