// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.system.health

import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.media.tags.testJpeg
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.work.FakeWorkRequests
import `in`.onpy.lightview.engine.work.StageId
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

class IssuesTest {
    private val pipeline = PipelineHarness()

    @Test
    fun `a retry asks a file's work again`() =
        runBlocking {
            pipeline.source.put("a.jpg", testJpeg("2025:07:14 18:32:10"))
            pipeline.source.failingReads["a.jpg"] = SourceError.ReadFailed
            pipeline.list()
            pipeline.readDetails()
            val work = FakeWorkRequests()

            pipeline.issues(work = work).retry(listOf(pipeline.catalog.assetAt("a.jpg")!!.id))

            assertEquals(setOf(StageId.Details, StageId.Derive, StageId.Previews, StageId.Analysis), work.asked.toSet())
        }

    @Test
    fun `a retry of a phone file asks the phone's index`() =
        runBlocking {
            pipeline.source.put("a.jpg", testJpeg("2025:07:14 18:32:10"))
            pipeline.list()
            val (_, onPhone) = pipeline.onPhone()
            val work = FakeWorkRequests()
            val issues = pipeline.issues(work = work)

            issues.retry(listOf(pipeline.catalog.assetAt("a.jpg")!!.id))
            assertEquals(0, work.phoneAsks)

            issues.retry(listOf(onPhone))
            assertEquals(1, work.phoneAsks)
        }
}
