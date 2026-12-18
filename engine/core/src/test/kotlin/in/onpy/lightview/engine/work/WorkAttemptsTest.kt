// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work

import `in`.onpy.lightview.engine.FakeMediaSource
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.library.scan.Scanner
import `in`.onpy.lightview.engine.source.SourceError
import kotlinx.coroutines.test.runTest
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals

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
            attempts.begin(WorkAttempts.Stage.Metadata, contentKey(), asset)
            attempts.fail(WorkAttempts.Stage.Metadata, contentKey(), SourceError.ReadFailed, "Connection reset")
            assertEquals(1, problems())

            source.put("a.jpg", size = 2_000, modifiedAt = Instant.parse("2025-01-01T00:00:00Z"))
            Scanner(catalog.db).scan(catalog.sourceId, source)
            attempts.begin(WorkAttempts.Stage.Metadata, contentKey(), asset)
            attempts.finish(WorkAttempts.Stage.Metadata, contentKey(), asset)

            assertEquals(0, problems())
        }

    @Test
    fun `a failed preview is no longer a problem once a master is kept another way`() =
        runTest {
            source.put("a.jpg")
            Scanner(catalog.db).scan(catalog.sourceId, source)
            attempts.begin(WorkAttempts.Stage.Master, contentKey(), catalog.assetAt("a.jpg")!!.id)
            attempts.fail(WorkAttempts.Stage.Master, contentKey(), SourceError.ReadFailed, "Connection reset")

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
                attempts.begin(WorkAttempts.Stage.Metadata, contentKey(), catalog.assetAt("a.jpg")!!.id)
                attempts.fail(WorkAttempts.Stage.Metadata, contentKey(), SourceError.ReadFailed, "Connection reset")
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
            attempts.begin(WorkAttempts.Stage.Metadata, contentKey(), catalog.assetAt("a.jpg")!!.id)
            attempts.fail(WorkAttempts.Stage.Metadata, contentKey(), SourceError.ReadFailed, "Connection reset")

            fun counts(at: Long) =
                catalog.db.workQueries
                    .pipelineCounts(now = at, since = 0)
                    .executeAsOne()
            val retryAt = counts(now.toEpochMilli()).details_retry_at!!

            assertEquals(1, counts(now.toEpochMilli()).details)
            assertEquals(2, counts(retryAt).details)
        }
}
