// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.system.status

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import `in`.onpy.lightview.engine.catalog.db.Processing_state
import `in`.onpy.lightview.engine.data.db.KeptSchema
import `in`.onpy.lightview.engine.data.db.openCatalog
import `in`.onpy.lightview.engine.data.kept.KeptStore
import `in`.onpy.lightview.engine.source.MediaKind
import `in`.onpy.lightview.engine.system.settings.EngineSettings
import `in`.onpy.lightview.engine.testBasics
import `in`.onpy.lightview.engine.work.PipelineStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Clock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StatusTest {
    @Test
    fun `unchanged status reads are paced instead of running on every trigger`() =
        runBlocking {
            val triggers = MutableSharedFlow<Int>(extraBufferCapacity = 64)
            var reads = 0
            val seen = mutableListOf<String>()
            val job =
                launch {
                    Status
                        .pace(
                            triggers.conflate(),
                            read = {
                                reads++
                                "same"
                            },
                            everyMs = 80,
                        ).collect { seen += it }
                }
            delay(10)
            repeat(30) { i ->
                triggers.emit(i)
                delay(6)
            }
            delay(20)
            job.cancel()

            assertEquals(listOf("same"), seen)
            assertTrue(reads <= 4, "expected paced reads (<= 4), got $reads")
        }

    @Test
    fun `distinct changes flow through after the wait`() =
        runBlocking {
            val triggers = MutableSharedFlow<String>(extraBufferCapacity = 4)
            val seen = mutableListOf<String>()
            val job = launch { Status.pace(triggers, read = { it }, everyMs = 40).take(2).toList(seen) }
            delay(10)
            triggers.emit("a")
            triggers.emit("a")
            delay(60)
            triggers.emit("b")
            job.join()

            assertEquals(listOf("a", "b"), seen)
        }

    @Test
    fun `rapid unchanged catalog writes collapse into one status read per interval`() =
        runBlocking {
            val catDriver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
            val keptDriver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { KeptSchema.create(it) }
            val catalog = openCatalog(catDriver)
            val kept = KeptStore(keptDriver)
            catalog.librarySourceQueries.insert("drive-plain", "root", "Photos", 0)
            val sourceId = catalog.librarySourceQueries.byRoot("drive-plain", "root").executeAsOne()
            catalog.sourceObjectQueries.insert(sourceId, "f1", "a.jpg", "", MediaKind.Image, 100L, 1L, 1L)
            val soId = catalog.librarySourceQueries.lastInsertedId().executeAsOne()
            catalog.assetQueries.insert("a1", soId, MediaKind.Image, 1L)
            catalog.assetMetadataQueries.upsertState(
                Processing_state("a1", "f1|100|1", 100L, 1L, 10L, 10L, null, 1L, "0".repeat(64)),
            )

            val feed =
                StatusFeed(
                    database = catalog,
                    kept = kept,
                    settings = flowOf(EngineSettings()),
                    nextPeriodicRun = flowOf(null),
                    pipeline = MutableStateFlow(PipelineStatus(running = null, stages = emptyList())),
                    phoneIndexing = MutableStateFlow(false),
                    storagePaused = flowOf(false),
                    basics = testBasics(Clock.systemUTC()),
                )

            var reads = 0
            val seen = mutableListOf<EngineStatus>()
            val collector =
                launch {
                    Status
                        .pace(
                            feed.changes(),
                            read = {
                                reads++
                                feed.read(it)
                            },
                            everyMs = 100,
                        ).collect { seen += it }
                }
            withTimeoutOrNull(1_000) {
                while (seen.isEmpty()) delay(5)
            }
            repeat(30) { i ->
                catalog.assetMetadataQueries.upsertState(
                    Processing_state("a1", "f1|100|1", 100L, 1L, 10L, 10L, null, i + 2L, "0".repeat(64)),
                )
                delay(5)
            }
            delay(30)
            collector.cancel()
            catDriver.close()
            keptDriver.close()

            assertEquals(1, seen.size)
            assertTrue(reads <= 4, "expected at most 4 status reads during 30 rapid writes, got $reads")
        }

    @Test
    fun `folderProgress matches due views across Drive and phone states`() {
        val catDriver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        val catalog = openCatalog(catDriver)
        catalog.workQueries.setMetadataTarget(extractorVersion = 2L, rulesVersion = 2L)
        catalog.workQueries.setThumbnailTarget(thumbVersion = 2L)

        catalog.librarySourceQueries.insert("drive-plain", "drive-root", "Drive", 0)
        val driveId = catalog.librarySourceQueries.byRoot("drive-plain", "drive-root").executeAsOne()
        catalog.librarySourceQueries.insert("phone", "phone", "Phone", 1)
        val phoneId = catalog.librarySourceQueries.byRoot("phone", "phone").executeAsOne()

        fun add(sourceId: Long, id: String, path: String, taken: Long, state: Processing_state? = null): String {
            val loc = "loc-$id"
            catalog.sourceObjectQueries.insert(sourceId, loc, "$id.jpg", path, MediaKind.Image, 100L, 1L, 1L)
            val soId = catalog.librarySourceQueries.lastInsertedId().executeAsOne()
            catalog.assetQueries.insert(id, soId, MediaKind.Image, taken)
            if (state != null) catalog.assetMetadataQueries.upsertState(state)
            return "$loc|100|1"
        }

        // 1. Drive pending metadata (no processing_state).
        add(driveId, "d-pending", "2026", 200L)
        // 2. Drive metadata done, needs thumbnail & master (and tile waiting because thumb_tier IS NULL).
        val kNeedsBoth =
            add(
                driveId,
                "d-needs",
                "2026",
                200L,
                Processing_state("d-needs", "loc-d-needs|100|1", 100L, 1L, 2L, 2L, null, 1L, "f1"),
            )
        catalog.previewQueries.setThumbnail(kNeedsBoth, 1L, null)
        // 3. Drive unreadable (error at current extractor version, fingerprint null so also pending unless ignored).
        val kUnreadable =
            add(
                driveId,
                "d-bad",
                "2026",
                200L,
                Processing_state("d-bad", "loc-d-bad|100|1", 100L, 1L, 2L, 2L, "corrupt", 1L, null),
            )
        catalog.userMirrorQueries.putIgnored("metadata", kUnreadable)
        // 4. Drive archived (needs thumbnail if thumb missing, but never master or tiles_waiting).
        add(
            driveId,
            "d-arch",
            "2026",
            200L,
            Processing_state("d-arch", "loc-d-arch|100|1", 100L, 1L, 2L, 2L, null, 1L, "f-arch"),
        )
        catalog.userMirrorQueries.putMark("f-arch", "archived")
        // 5. Drive cleaned (never pending metadata or pending thumbnail).
        val kCleaned =
            add(
                driveId,
                "d-clean",
                "2026",
                200L,
                Processing_state("d-clean", "loc-d-clean|100|1", 100L, 1L, 1L, 1L, null, 1L, "f-clean"),
            )
        catalog.previewQueries.setMaster(kCleaned, "cleaned")
        catalog.previewQueries.setThumbnail(kCleaned, 1L, "embedded")
        // 6. Drive skipped folder (excluded from everything).
        add(driveId, "d-skip", "Skipped", 200L)
        catalog.librarySourceQueries.skip(driveId, "Skipped")
        // 7. Phone pending metadata (counts pending, never thumbnails/masters/tiles).
        add(phoneId, "p-pending", "DCIM/Camera", 200L)
        // 8. Phone done (never thumbnails/masters/tiles).
        add(
            phoneId,
            "p-done",
            "DCIM/Camera",
            200L,
            Processing_state("p-done", "loc-p-done|100|1", 100L, 1L, 2L, 2L, null, 1L, "f-phone"),
        )

        val progress =
            catalog.workQueries
                .folderProgress(since = 100L)
                .executeAsList()
                .associateBy { it.source_id }
        val drive = progress.getValue(driveId)
        val phone = progress.getValue(phoneId)

        assertEquals(1L, drive.pending)
        assertEquals(1L, drive.unreadable)
        assertEquals(3L, drive.pending_thumbnails) // d-needs, d-bad (done row exists with same size/mod), d-arch
        assertEquals(2L, drive.pending_masters) // d-needs, d-bad
        assertEquals(1L, drive.tiles_waiting) // d-needs (preview_state row exists with thumb_tier IS NULL)

        assertEquals(1L, phone.pending)
        assertEquals(0L, phone.unreadable)
        assertEquals(0L, phone.pending_thumbnails)
        assertEquals(0L, phone.pending_masters)
        assertEquals(0L, phone.tiles_waiting)
        catDriver.close()
    }
}
