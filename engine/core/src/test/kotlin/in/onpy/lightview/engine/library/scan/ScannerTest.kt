// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.scan
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.data.db.ScanStatus
import `in`.onpy.lightview.engine.source.FakeMediaSource
import `in`.onpy.lightview.engine.source.MediaKind
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.drive.DrivePacer
import `in`.onpy.lightview.engine.source.drive.DriveSource
import `in`.onpy.lightview.engine.source.drive.FakeDrive
import `in`.onpy.lightview.engine.source.drive.Token
import `in`.onpy.lightview.engine.source.drive.TokenProvider
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ScannerTest {
    private val catalog = TestCatalog()
    private val source = FakeMediaSource()

    // Most tests here use a few files, where losing one exceeds the guard's 5%; the
    // guard has its own test.
    private val scanner = Scanner(catalog.db, sweepGuard = SweepGuard(maxShare = 1.0))

    private suspend fun scan() = scanner.scan(catalog.sourceId, source)

    @Test
    fun `an index request walks each folder once, even when it is restarted`() =
        runTest {
            source.put("2024/a.jpg")
            val requested = System.currentTimeMillis()
            scan()

            assertFalse(scanner.needsWalk(catalog.sourceId, freshSince = requested))
            assertTrue(scanner.needsWalk(catalog.sourceId, freshSince = System.currentTimeMillis() + 1))
        }

    @Test
    fun `a complete walk is repeated within a day, not every few hours`() =
        runTest {
            source.put("2024/a.jpg")
            val walked = Instant.parse("2026-11-13T08:00:00Z")
            Scanner(catalog.db, Clock.fixed(walked, ZoneOffset.UTC)).scan(catalog.sourceId, source)

            fun dueAfter(hours: Long) =
                Scanner(catalog.db, Clock.fixed(walked.plus(Duration.ofHours(hours)), ZoneOffset.UTC))
                    .needsWalk(catalog.sourceId)
            assertFalse(dueAfter(7))
            assertTrue(dueAfter(21))
        }

    @Test
    fun `a walk due by age starts in the open app only once the last complete walk is overdue`() =
        runTest {
            source.put("2024/a.jpg")
            val walked = Instant.parse("2026-11-13T08:00:00Z")
            Scanner(catalog.db, Clock.fixed(walked, ZoneOffset.UTC)).scan(catalog.sourceId, source)

            fun dueAfter(hours: Long, background: Boolean) =
                Scanner(catalog.db, Clock.fixed(walked.plus(Duration.ofHours(hours)), ZoneOffset.UTC))
                    .needsWalk(catalog.sourceId, background = background)
            assertTrue(dueAfter(21, background = true))
            assertFalse(dueAfter(21, background = false))
            assertTrue(dueAfter(73, background = false))
        }

    @Test
    fun `a first walk, an asked walk and an unfinished walk start in the open app too`() =
        runTest {
            source.put("2024/a.jpg")
            source.put("2025/b.jpg")
            val firstDue = scanner.needsWalk(catalog.sourceId, background = false)
            var folders = 0
            scanner.scan(catalog.sourceId, source) { folders++ < 1 }
            val unfinishedDue = scanner.needsWalk(catalog.sourceId, background = false)
            scan()

            assertTrue(firstDue)
            assertTrue(unfinishedDue)
            assertFalse(scanner.needsWalk(catalog.sourceId, background = false))
            assertTrue(scanner.needsWalk(catalog.sourceId, System.currentTimeMillis() + 1, background = false))
        }

    @Test
    fun `a folder hidden everywhere that no walk placed yet is walked at once, and its files leave`() =
        runTest {
            source.put("home/a.jpg")
            source.put("trip/b.jpg")
            scan()
            // A walk of a catalog from before folders were kept by ID: none placed.
            catalog.driver.execute(null, "DELETE FROM folder_dir", 0)
            // FakeMediaSource names each folder by its path.
            catalog.db.librarySourceQueries.exclude(catalog.sourceId, "trip")

            assertTrue(scanner.needsWalk(catalog.sourceId))
            scan()
            assertFalse(scanner.needsWalk(catalog.sourceId))
            assertEquals(1, catalog.visibleAssets())
        }

    @Test
    fun `a reconnected folder keeps its photos, each file listed at the new place taking over the old one`() =
        runTest {
            source.put("Photos/2024/a.jpg", size = 1_000)
            source.put("Photos/2024/b.jpg", size = 2_000)
            scan()
            val before = catalog.assetAt("Photos/2024/a.jpg")!!.id

            val moved =
                FakeMediaSource().apply {
                    put("Library/a.jpg", size = 1_000)
                    put("Library/b.jpg", size = 2_000)
                }
            catalog.db.librarySourceQueries.reconnect("drive", "new-root", catalog.sourceId)
            scanner.scan(catalog.sourceId, moved)

            assertEquals(before, catalog.assetAt("Library/a.jpg")?.id)
            assertEquals(2, catalog.visibleAssets())
        }

    @Test
    fun `a folder reconnected during its first walk is walked at the new place alone`() =
        runTest {
            source.put("Photos/a.jpg", size = 1_000)
            var folders = 0
            scanner.scan(catalog.sourceId, source) { folders++ == 0 }

            val moved = FakeMediaSource(ids = "new:").apply { put("Library/b.jpg", size = 2_000) }
            catalog.db.librarySourceQueries.reconnect("drive", "new-root", catalog.sourceId)
            catalog.db.scanRunQueries.startOver(catalog.sourceId)
            assertTrue(scanner.needsWalk(catalog.sourceId))
            val report = scanner.scan(catalog.sourceId, moved)

            assertEquals(ScanStatus.Complete, report.status)
            assertEquals(1, catalog.visibleAssets())
        }

    @Test
    fun `a walk of the old place ends when the folder is reconnected under it`() =
        runTest {
            source.put("Photos/a.jpg")
            var folders = 0
            val report =
                scanner.scan(catalog.sourceId, source) {
                    if (folders++ == 1) catalog.db.scanRunQueries.startOver(catalog.sourceId)
                    true
                }

            assertEquals(ScanStatus.Interrupted, report.status)
            assertEquals(0, catalog.visibleAssets())
        }

    @Test
    fun `a reconnected folder of look-alike files keeps each at its place, and only a removed file is gone`() =
        runTest {
            // Copies in two folders: the same kind, size and modified time, so only their place tells them apart.
            val sameTime = Instant.parse("2024-05-05T10:00:00Z")
            source.put("2024/a.jpg", size = 100, modifiedAt = sameTime)
            source.put("best/a.jpg", size = 100, modifiedAt = sameTime)
            source.put("2024/b.jpg", size = 200)
            scan()
            val before = catalog.assetAt("2024/a.jpg")!!.id

            val again =
                FakeMediaSource(ids = "new:").apply {
                    put("2024/a.jpg", size = 100, modifiedAt = sameTime)
                    put("best/a.jpg", size = 100, modifiedAt = sameTime)
                }
            catalog.db.librarySourceQueries.reconnect("drive", "new-root", catalog.sourceId)
            scanner.scan(catalog.sourceId, again)

            assertEquals(before, catalog.assetAt("new:2024/a.jpg")?.id)
            assertEquals(listOf("b.jpg"), gone())
        }

    @Test
    fun `a gone twin of a present file is not counted, and the next walk removes it`() =
        runTest {
            source.put("2024/a.jpg", size = 100)
            scan()
            // A twin as walks before same-place matching left them: the file under a new
            // locator, beside its old row marked missing.
            val queries = catalog.db.sourceObjectQueries
            val old = queries.knownForSource(catalog.sourceId).executeAsOne()
            queries.markMissingById(1, old.id)
            queries.insert(catalog.sourceId, "new:2024/a.jpg", "a.jpg", "2024", MediaKind.Image, 100, 0, scan = 0)
            val reported = gone()

            scanner.scan(catalog.sourceId, FakeMediaSource(ids = "new:").apply { put("2024/a.jpg", size = 100) })

            assertEquals(emptyList(), reported)
            assertEquals(
                listOf("new:2024/a.jpg"),
                queries.knownForSource(catalog.sourceId).executeAsList().map { it.locator },
            )
            assertEquals(1, catalog.visibleAssets())
        }

    private fun gone() =
        catalog.db.sourceObjectQueries
            .gone(catalog.sourceId)
            .executeAsList()
            .map { it.name }

    @Test
    fun `catalogs media files and ignores everything else`() =
        runTest {
            source.put("2024/a.jpg")
            source.put("2024/b.HEIC")
            source.put("videos/c.mp4")
            source.put("2024/a.jpg.json")
            source.put("notes.txt")
            source.put("2024/._a.jpg") // macOS AppleDouble metadata beside a copied file

            val report = scan()

            assertEquals(ScanStatus.Complete, report.status)
            assertEquals(3, catalog.visibleAssets())
            assertEquals(3, report.ignored)
        }

    @Test
    fun `a walk stopped part-way resumes at its next folder`() =
        runTest {
            listOf("a", "b", "c").forEach { dir -> repeat(2) { source.put("$dir/p$it.jpg") } }

            val stopped = scanner.scan(catalog.sourceId, source) { source.listed.size < 2 }
            val resumed = scan()

            assertEquals(ScanStatus.Running to 2L, stopped.status to stopped.seen)
            assertEquals(ScanStatus.Complete, resumed.status)
            assertEquals(listOf("", "a", "b", "c"), source.listed)
            assertEquals(6, catalog.visibleAssets())
        }

    @Test
    fun `a walk waits while the source is down and marks nothing missing`() =
        runTest {
            source.put("a.jpg")
            source.put("b.jpg")
            scan()

            source.remove("b.jpg")
            source.down = SourceError.Offline
            val waiting = scan()
            source.down = null
            val resumed = scan()

            assertEquals(
                Triple(ScanStatus.Running, SourceError.Offline, 0L),
                Triple(waiting.status, waiting.cause, waiting.missing),
            )
            assertEquals(ScanStatus.Complete to 1L, resumed.status to resumed.missing)
        }

    @Test
    fun `a hidden folder hides only its own files, is never swept, and comes back when shown again`() =
        runTest {
            source.put("home/a.jpg")
            source.put("trip/b.jpg")
            source.put("trip/c.jpg")
            source.put("trip/day 1/d.jpg")
            scan()

            catalog.db.skipFolder(catalog.sourceId, "trip", skipped = true)
            // Gone from the source while hidden: a hidden folder's files are never marked missing.
            source.remove("trip/b.jpg")
            val walked = scan()
            val whileHidden = catalog.visibleAssets()
            catalog.db.skipFolder(catalog.sourceId, "trip", skipped = false)

            assertEquals(ScanStatus.Complete to 0L, walked.status to walked.missing)
            assertEquals(2, whileHidden, "trip/day 1 keeps its own tick")
            assertEquals(4, catalog.visibleAssets())
        }

    @Test
    fun `a folder deep inside can be hidden on its own`() =
        runTest {
            source.put("trip/a.jpg")
            source.put("trip/day 1/b.jpg")
            source.put("trip/day 1/morning/c.jpg")
            scan()

            catalog.db.skipFolder(catalog.sourceId, "trip/day 1", skipped = true)

            assertEquals(2, catalog.visibleAssets())
        }

    @Test
    fun `rescan counts the changed file only`() =
        runTest {
            source.put("a.jpg")
            source.put("b.jpg")
            scan()

            source.put("b.jpg", size = 2_000)
            val report = scan()

            assertEquals(1, report.changed)
        }

    @Test
    fun `incomplete walk adds new files but marks nothing missing`() =
        runTest {
            source.put("kept/a.jpg")
            source.put("flaky/b.jpg")
            scan()

            source.put("kept/new.jpg")
            source.unreadableDirs += "flaky"
            val report = scan()

            assertEquals(ScanStatus.Incomplete, report.status)
            assertEquals(listOf("flaky"), report.failedDirs)
            assertEquals(0, report.missing)
            assertNull(catalog.assetAt("flaky/b.jpg")!!.missing_since)
            assertEquals(3, catalog.visibleAssets())
        }

    @Test
    fun `an incomplete walk is repeated within hours only when its failure may pass on its own`() =
        runTest {
            source.put("kept/a.jpg")
            source.put("locked/b.jpg")
            source.unreadableDirs += "locked"
            val walked = Instant.parse("2026-11-13T08:00:00Z")

            fun dueAfter(hours: Long) =
                Scanner(catalog.db, Clock.fixed(walked.plus(Duration.ofHours(hours)), ZoneOffset.UTC))
                    .needsWalk(catalog.sourceId)
            Scanner(catalog.db, Clock.fixed(walked, ZoneOffset.UTC)).scan(catalog.sourceId, source)
            val lasting = dueAfter(7) to dueAfter(21)
            source.dirError = SourceError.Offline
            Scanner(catalog.db, Clock.fixed(walked, ZoneOffset.UTC)).scan(catalog.sourceId, source)

            assertEquals(false to true, lasting)
            assertTrue(dueAfter(7))
        }

    @Test
    fun `a walk that finds nothing new reports no change`() =
        runTest {
            source.put("a.jpg")
            scan()

            assertFalse(scan().changedFiles)
        }

    @Test
    fun `a folder that failed listing stays listed as unlisted until a walk lists it`() =
        runTest {
            source.put("kept/a.jpg")
            source.put("flaky/b.jpg")
            source.unreadableDirs += "flaky"
            scan()
            val failed =
                catalog.db.walkQueries
                    .unlisted()
                    .executeAsList()

            source.unreadableDirs.clear()
            scan()

            assertEquals(listOf("flaky" to SourceError.Unknown.name), failed.map { it.path to it.error })
            assertEquals(
                0,
                catalog.db.walkQueries
                    .unlistedCount()
                    .executeAsOne(),
            )
        }

    @Test
    fun `missing file is hidden and keeps its asset when it returns`() =
        runTest {
            source.put("a.jpg")
            scan()
            val assetId = catalog.assetAt("a.jpg")!!.id

            source.remove("a.jpg")
            assertEquals(1, scan().missing)
            assertNotNull(catalog.assetAt("a.jpg")!!.missing_since)
            assertEquals(0, catalog.visibleAssets())

            source.put("a.jpg")
            assertEquals(1, scan().reappeared)
            assertEquals(assetId, catalog.assetAt("a.jpg")!!.id)
            assertEquals(1, catalog.visibleAssets())
        }

    @Test
    fun `a sweep hiding much of a folder is held until the user approves it`() =
        runTest {
            repeat(100) { source.put("p$it.jpg") }
            val guarded = Scanner(catalog.db)
            guarded.scan(catalog.sourceId, source)

            repeat(90) { source.remove("p$it.jpg") }
            val held = guarded.scan(catalog.sourceId, source)
            val visibleWhileHeld = catalog.visibleAssets()
            Sweep(catalog.db).resolveHeld(catalog.sourceId, hide = true)

            assertEquals(90L to 100L, held.heldMissing to visibleWhileHeld)
            assertEquals(10, catalog.visibleAssets())
        }

    // The held sweep left the hidden folder's files out, so approving it now could hide more than it said.
    @Test
    fun `showing a hidden folder again releases a sweep held while it was hidden`() =
        runTest {
            repeat(100) { source.put("home/p$it.jpg") }
            source.put("trip/t.jpg")
            val guarded = Scanner(catalog.db)
            guarded.scan(catalog.sourceId, source)
            catalog.db.skipFolder(catalog.sourceId, "trip", skipped = true)
            repeat(90) { source.remove("home/p$it.jpg") }
            source.remove("trip/t.jpg")
            assertNotNull(guarded.scan(catalog.sourceId, source).heldMissing)

            catalog.db.skipFolder(catalog.sourceId, "trip", skipped = false)

            assertEquals(0L, Sweep(catalog.db).resolveHeld(catalog.sourceId, hide = true))
            assertEquals(101, catalog.visibleAssets())
        }

    // A tenth of a small folder is over the share, but too few files to need asking.
    @Test
    fun `deleting a photo from a small folder is not held`() =
        runTest {
            repeat(10) { source.put("p$it.jpg") }
            val guarded = Scanner(catalog.db)
            guarded.scan(catalog.sourceId, source)

            source.remove("p0.jpg")
            val report = guarded.scan(catalog.sourceId, source)

            assertEquals(null to 1L, report.heldMissing to report.missing)
        }

    // An empty listing reported as success looks like every file deleted.
    @Test
    fun `a small folder that lists empty is held`() =
        runTest {
            repeat(5) { source.put("p$it.jpg") }
            val guarded = Scanner(catalog.db)
            guarded.scan(catalog.sourceId, source)

            repeat(5) { source.remove("p$it.jpg") }
            val report = guarded.scan(catalog.sourceId, source)

            assertEquals(5L, report.heldMissing)
            assertEquals(5, catalog.visibleAssets())
        }

    @Test
    fun `a file left out of a listing is not hidden while its path still answers`() =
        runTest {
            source.put("a.jpg")
            source.put("b.jpg")
            scan()

            source.unlisted += "b.jpg"
            val report = scan()

            assertEquals(0, report.missing)
            assertEquals(2, catalog.visibleAssets())
        }

    @Test
    fun `a file is not hidden while its source cannot confirm it gone`() =
        runTest {
            source.put("a.jpg")
            source.put("b.jpg")
            scan()

            source.remove("b.jpg")
            source.probesDown = SourceError.Offline
            val unconfirmed = scan()
            source.probesDown = null
            val confirmed = scan()

            assertEquals(0L to 1L, unconfirmed.missing to confirmed.missing)
        }

    @Test
    fun `moved or renamed file keeps its asset`() =
        runTest {
            source.put("inbox/IMG_1.jpg", size = 1_234)
            source.put("inbox/IMG_2.jpg", size = 5_678)
            scan()
            val movedId = catalog.assetAt("inbox/IMG_1.jpg")!!.id
            val renamedId = catalog.assetAt("inbox/IMG_2.jpg")!!.id

            source.move("inbox/IMG_1.jpg", "2024/trip/IMG_1.jpg")
            source.move("inbox/IMG_2.jpg", "inbox/beach.jpg")
            val report = scan()

            assertEquals(2, report.moved)
            assertEquals(0, report.added)
            assertEquals(0, report.missing)
            assertEquals(movedId, catalog.assetAt("2024/trip/IMG_1.jpg")!!.id)
            assertEquals(renamedId, catalog.assetAt("inbox/beach.jpg")!!.id)
        }

    @Test
    fun `a file moved on Drive keeps its ID, its asset and shows its new folder and name`() =
        runTest {
            val folder = Files.createTempDirectory("drive").toFile()
            folder.resolve("inbox").mkdirs()
            folder.resolve("inbox/IMG_1.jpg").writeBytes(ByteArray(100))
            FakeDrive(folder).use { drive ->
                val tokens =
                    object : TokenProvider {
                        override fun token() = Token.Granted(drive.token)

                        override fun invalidate(token: String) = Unit
                    }
                val source = DriveSource("root", tokens, drive.api, pacer = DrivePacer(sleep = {}))
                scanner.scan(catalog.sourceId, source)
                val before =
                    catalog.db.sourceObjectQueries
                        .knownForSource(catalog.sourceId)
                        .executeAsOne()

                drive.move("inbox/IMG_1.jpg", "2024/trip/beach.jpg")
                val report = scanner.scan(catalog.sourceId, source)

                val after =
                    catalog.db.sourceObjectQueries
                        .knownForSource(catalog.sourceId)
                        .executeAsOne()
                assertEquals(before.id to before.locator, after.id to after.locator)
                assertEquals("2024/trip" to "beach.jpg", after.parent_path to after.name)
                assertEquals(1L to 0L, report.moved to report.added)
            }
            folder.deleteRecursively()
        }

    @Test
    fun `ambiguous move candidates are not relinked`() =
        runTest {
            val sameTime = Instant.parse("2024-05-05T10:00:00Z")
            source.put("a.jpg", size = 100, modifiedAt = sameTime)
            source.put("b.jpg", size = 100, modifiedAt = sameTime)
            scan()
            val oldIds = setOf(catalog.assetAt("a.jpg")!!.id, catalog.assetAt("b.jpg")!!.id)

            source.move("a.jpg", "x/a.jpg")
            source.move("b.jpg", "x/b.jpg")
            val report = scan()

            assertEquals(0, report.moved)
            assertEquals(2, report.missing)
            assertEquals(false, catalog.assetAt("x/a.jpg")!!.id in oldIds)
        }

    @Test
    fun `an unexpected failure is recorded as a failed run with its error`() =
        runTest {
            source.put("a.jpg")
            source.failListing = IllegalStateException("provider bug")

            val report = scan()

            assertEquals(ScanStatus.Failed, report.status)
            val run =
                catalog.db.scanRunQueries
                    .byId(report.runId)
                    .executeAsOne()
            assertEquals(ScanStatus.Failed, run.status)
            assertNotNull(run.error)
        }

    @Test
    fun `indexes a full-size synthetic library`() =
        runTest {
            val count = 15_700
            repeat(count) { i -> source.put("%04d/%02d/IMG_%05d.jpg".format(2010 + i % 15, i % 12 + 1, i), size = 1) }

            val big = Scanner(catalog.db)
            val report = big.scan(catalog.sourceId, source)
            val rescan = big.scan(catalog.sourceId, source)

            assertEquals(count.toLong(), report.added)
            assertEquals(0, rescan.added + rescan.changed + rescan.missing)
            assertEquals(count.toLong(), catalog.visibleAssets())
        }
}
