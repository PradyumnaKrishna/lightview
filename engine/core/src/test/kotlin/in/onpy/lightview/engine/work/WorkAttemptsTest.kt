// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work

import `in`.onpy.lightview.engine.MutableClock
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.library.scan.Scanner
import `in`.onpy.lightview.engine.source.FakeMediaSource
import `in`.onpy.lightview.engine.source.SourceError
import kotlinx.coroutines.test.runTest
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WorkAttemptsTest {
    private val catalog = TestCatalog()
    private val source = FakeMediaSource()
    private val attempts = WorkAttempts(catalog.db, Clock.systemUTC())

    private fun problems() =
        catalog.db.workQueries
            .problemCount()
            .executeAsOne()

    private fun contentKey() =
        catalog.db.previewQueries
            .contentOf(catalog.assetAt("a.jpg")!!.id)
            .executeAsOne()
            .content_key

    @Test
    fun `a file that failed, then changed and was processed, is no longer a problem`() =
        runTest {
            source.put("a.jpg")
            Scanner(catalog.db).scan(catalog.sourceId, source)
            val asset = catalog.assetAt("a.jpg")!!.id
            attempts.begin(StageId.Details, contentKey(), asset)
            attempts.fail(StageId.Details, contentKey(), SourceError.ReadFailed, "Connection reset")
            assertEquals(1, problems())

            source.put("a.jpg", size = 2_000, modifiedAt = Instant.parse("2025-01-01T00:00:00Z"))
            Scanner(catalog.db).scan(catalog.sourceId, source)
            attempts.begin(StageId.Details, contentKey(), asset)
            attempts.finish(StageId.Details, contentKey(), asset)

            assertEquals(0, problems())
        }

    @Test
    fun `attempts are kept under their stages' stored names`() =
        runTest {
            source.put("a.jpg")
            Scanner(catalog.db).scan(catalog.sourceId, source)
            val asset = catalog.assetAt("a.jpg")!!.id
            val stored =
                mapOf(
                    StageId.Details to "metadata",
                    StageId.Previews to "master",
                    StageId.Analysis to "analysis",
                )
            stored.forEach { (stage, name) ->
                attempts.begin(stage, contentKey(), asset)
                assertEquals(
                    1L,
                    catalog.db.workQueries
                        .attemptOf(name, contentKey())
                        .executeAsOneOrNull(),
                    name,
                )
            }
        }

    @Test
    fun `a failed preview is no longer a problem once a master is kept another way`() =
        runTest {
            source.put("a.jpg")
            Scanner(catalog.db).scan(catalog.sourceId, source)
            attempts.begin(StageId.Previews, contentKey(), catalog.assetAt("a.jpg")!!.id)
            attempts.fail(StageId.Previews, contentKey(), SourceError.ReadFailed, "Connection reset")

            // A master kept before (a restore, or the same content under another file).
            catalog.db.previewQueries.setMaster(contentKey(), "kept")

            assertEquals(0, problems())
        }

    @Test
    fun `details set aside are no work left for the pipeline`() =
        runTest {
            source.put("a.jpg")
            source.put("b.jpg")
            Scanner(catalog.db).scan(catalog.sourceId, source)
            repeat(attempts.maxAttempts) {
                attempts.begin(StageId.Details, contentKey(), catalog.assetAt("a.jpg")!!.id)
                attempts.fail(StageId.Details, contentKey(), SourceError.ReadFailed, "Connection reset")
            }

            assertEquals(
                1,
                catalog.db.workQueries
                    .pipelineCounts(now = System.currentTimeMillis(), since = 0)
                    .executeAsOne()
                    .details,
            )
        }

    @Test
    fun `details waiting out a backoff are no work left until it ends`() =
        runTest {
            source.put("a.jpg")
            source.put("b.jpg")
            Scanner(catalog.db).scan(catalog.sourceId, source)
            val now = Instant.parse("2026-11-13T08:00:00Z")
            val attempts = WorkAttempts(catalog.db, Clock.fixed(now, ZoneOffset.UTC))
            attempts.begin(StageId.Details, contentKey(), catalog.assetAt("a.jpg")!!.id)
            attempts.fail(StageId.Details, contentKey(), SourceError.ReadFailed, "Connection reset")

            fun counts(at: Long) =
                catalog.db.workQueries
                    .pipelineCounts(now = at, since = 0)
                    .executeAsOne()
            val retryAt = counts(now.toEpochMilli()).details_retry_at!!

            assertEquals(1, counts(now.toEpochMilli()).details)
            assertEquals(2, counts(retryAt).details)
        }

    @Test
    fun `a deferred attempt waits a growing backoff and is never parked`() =
        runTest {
            source.put("a.jpg")
            Scanner(catalog.db).scan(catalog.sourceId, source)
            val clock = MutableClock()
            val attempts = WorkAttempts(catalog.db, clock)
            val asset = catalog.assetAt("a.jpg")!!.id

            fun retryAt() =
                catalog.db.workQueries
                    .pipelineCounts(now = clock.millis(), since = 0)
                    .executeAsOne()
                    .details_retry_at!!
            val waits =
                List(attempts.maxAttempts + 1) {
                    assertTrue(attempts.begin(StageId.Details, contentKey(), asset))
                    attempts.defer(StageId.Details, contentKey())
                    (retryAt() - clock.millis()).also { clock.now = Instant.ofEpochMilli(retryAt()) }
                }

            assertEquals(waits.sorted(), waits)
            assertTrue(waits.last() > waits.first())
            assertEquals(0, problems())
            assertEquals(
                1,
                catalog.db.workQueries
                    .pipelineCounts(now = clock.millis(), since = 0)
                    .executeAsOne()
                    .details,
            )
        }
}
