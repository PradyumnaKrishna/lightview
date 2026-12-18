// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.system.health
import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.data.db.StorageFull
import `in`.onpy.lightview.engine.media.tags.testJpeg
import kotlinx.coroutines.runBlocking
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals

class HealthTest {
    private val pipeline = PipelineHarness()
    private var facts = DeviceFacts(true, false, StandbyBucket.Active, false, false, false, freeBytes = 10_000_000_000)
    private var spent = false
    private var paused: StorageFull? = null

    private fun health() =
        Health(pipeline.catalog.db, pipeline.issues(), { facts }, { spent }, { paused }, { emptySet() }, pipeline.clock)

    private suspend fun check(kind: CheckKind): Check = health().checks().single { it.kind == kind }

    private suspend fun listedThenLater(later: Duration) {
        pipeline.source.put("a.jpg", testJpeg("2025:07:14 10:00:00"))
        pipeline.list()
        pipeline.clock.advance(later)
    }

    @Test
    fun `a folder not listed completely in two days needs the user, who can index now`() =
        runBlocking {
            listedThenLater(Duration.ofHours(47))
            assertEquals(Severity.Fine, check(CheckKind.Listing).severity)

            pipeline.clock.advance(Duration.ofHours(2))
            val listing = check(CheckKind.Listing)
            assertEquals(Severity.NeedsYou, listing.severity)
            assertEquals(CheckAction.IndexNow, listing.action)
        }

    @Test
    fun `the phone's own photos never count as a folder left unlisted`() =
        runBlocking {
            pipeline.catalog.driver.execute(null, "UPDATE library_source SET on_phone = 1", 0)
            listedThenLater(Duration.ofDays(3))

            assertEquals(emptyList(), health().checks().filter { it.kind == CheckKind.Listing })
        }

    @Test
    fun `details waiting a day because today's budget is spent are handled, not the user's to fix`() =
        runBlocking {
            listedThenLater(Duration.ofHours(25))
            spent = true

            assertEquals(Severity.Handled, check(CheckKind.Details).severity)
            spent = false
            assertEquals(Severity.NeedsYou, check(CheckKind.Details).severity)
        }

    @Test
    fun `a pass paused for storage needs the user even with space back above the floor`() =
        runBlocking {
            paused = StorageFull(freeBytes = null, detail = "disk full")

            assertEquals(Severity.NeedsYou, check(CheckKind.Storage).severity)
        }

    @Test
    fun `a file a complete walk no longer finds is gone from its own library folder only`() =
        runBlocking {
            pipeline.source.put("a.jpg")
            pipeline.source.put("trip/b.jpg")
            pipeline.list()
            pipeline.source.remove("trip/b.jpg")
            pipeline.list()

            val issues = pipeline.issues()
            val gone = issues.gone(pipeline.catalog.sourceId).files
            assertEquals(listOf("trip" to "b.jpg"), gone.map { it.folder to it.name })
            assertEquals(emptyList(), issues.gone(pipeline.catalog.sourceId + 1).files)
        }

    @Test
    fun `the report counts the files a complete walk no longer finds`() =
        runBlocking {
            pipeline.source.put("a.jpg")
            pipeline.source.put("b.jpg")
            pipeline.list()
            pipeline.source.remove("b.jpg")
            pipeline.list()

            val report = health().report()

            assertEquals(GroupCount(files = 1, hidden = 0), report.gone)
        }

    @Test
    fun `power saving shows, but the app can't fix it`() =
        runBlocking {
            facts = facts.copy(powerSave = true)

            assertEquals(Severity.CantFixHere, check(CheckKind.PowerSave).severity)
        }
}
