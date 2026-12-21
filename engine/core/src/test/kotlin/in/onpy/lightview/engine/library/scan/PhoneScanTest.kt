// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.scan
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.browse.FakePhoneMedia
import `in`.onpy.lightview.engine.data.db.ScanStatus
import `in`.onpy.lightview.engine.source.PhoneSource
import `in`.onpy.lightview.engine.source.TrashMove
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PhoneScanTest {
    private val catalog = TestCatalog()
    private val media = FakePhoneMedia()
    private val scanner = Scanner(catalog.db, sweepGuard = SweepGuard.PROBES_ONLY)
    private val feed = Feed(catalog.db)
    private val sweep = Sweep(catalog.db)

    private suspend fun walk() =
        assertEquals(ScanStatus.Complete, scanner.scan(catalog.sourceId, PhoneSource(media)).status)

    private suspend fun follow() = feed.follow(catalog.sourceId, PhoneSource(media))

    private fun file(id: Long) =
        catalog.db.sourceObjectQueries
            .knownAt(catalog.sourceId, id.toString())
            .executeAsOneOrNull()

    @Test
    fun `a generation step adds and changes files, and a removal is swept by ID, hiding only it, with no walk`() =
        runTest {
            val kept = media.add("DCIM/Camera", "a.jpg")
            val changed = media.add("DCIM/Camera", "b.jpg")
            val removed = media.add("Pictures", "c.jpg")
            walk()
            assertEquals("DCIM/Camera", file(kept)?.parent_path)

            val added = media.add("Pictures/Trip/Day 1", "d.jpg")
            media.change(changed, ByteArray(200))
            assertIs<FeedReport.Read>(follow())
            assertEquals("Pictures/Trip/Day 1", file(added)?.parent_path)
            assertEquals(200, file(changed)?.size)

            media.remove(removed)
            val source = PhoneSource(media)
            assertTrue(assertIs<FeedReport.Read>(follow()).removed)
            assertTrue(sweep.absent(catalog.sourceId, source, source.present()!!))
            assertNotNull(file(removed)?.missing_since)
            assertNull(file(kept)?.missing_since)
            assertFalse(scanner.needsWalk(catalog.sourceId))
        }

    @Test
    fun `a photo deleted on the phone is hidden but never listed as gone`() =
        runTest {
            catalog.driver.execute(null, "UPDATE library_source SET on_phone = 1", 0)
            val removed = media.add("DCIM/Camera", "a.jpg")
            media.add("DCIM/Camera", "b.jpg")
            walk()
            media.remove(removed)
            walk()

            assertNotNull(file(removed)?.missing_since)
            assertEquals(
                0,
                catalog.db.sourceObjectQueries
                    .goneCounts()
                    .executeAsOne()
                    .shown,
            )
        }

    @Test
    fun `moving to the trash and back shows at once, with no listing`() =
        runTest {
            val photo = media.add("DCIM/Camera", "a.jpg")
            walk()
            val id = file(photo)!!.id

            sweep.trashed(listOf(id), TrashMove.ToTrash)
            assertEquals(0, catalog.visibleAssets())

            sweep.trashed(listOf(id), TrashMove.Restore)
            assertEquals(1, catalog.visibleAssets())
        }

    @Test
    fun `with only picked photos readable, a sweep by ID hides nothing and leaves it to a walk`() =
        runTest {
            val picked = media.add("DCIM/Camera", "a.jpg")
            val other = media.add("DCIM/Camera", "b.jpg")
            walk()
            media.picked = setOf(picked)
            val source = PhoneSource(media)

            assertFalse(sweep.absent(catalog.sourceId, source, source.present()!!))
            assertNull(file(other)?.missing_since)
            assertTrue(scanner.needsWalk(catalog.sourceId))
        }

    @Test
    fun `with only picked photos readable, a walk marks nothing missing`() =
        runTest {
            val picked = media.add("DCIM/Camera", "a.jpg")
            val other = media.add("DCIM/Camera", "b.jpg")
            walk()
            media.picked = setOf(picked)
            walk()
            assertNull(file(other)?.missing_since)
        }
}
