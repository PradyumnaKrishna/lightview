// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.browse.timeline

import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.browse.FakePhoneMedia
import `in`.onpy.lightview.engine.library.scan.Sweep
import `in`.onpy.lightview.engine.source.MediaKind
import `in`.onpy.lightview.engine.source.TrashMove
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import java.time.Clock
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals

class PhoneTrashTest {
    private val catalog = TestCatalog().apply { driver.execute(null, "UPDATE folder SET on_phone = 1", 0) }
    private val media = FakePhoneMedia()
    private val contents = TrashContents(catalog.db, media)
    private val trash =
        PhoneTrash(catalog.db, contents, Sweep(catalog.db, Clock.systemUTC()), Dispatchers.Unconfined)

    /** Phone photos of the IDs 1 to [count], as `p-1` and on. */
    private fun photos(count: Int): List<String> =
        catalog.db.transactionWithResult {
            (1..count).map { i ->
                catalog.db.sourceObjectQueries.insert(
                    catalog.sourceId,
                    i.toString(),
                    "IMG_$i.jpg",
                    "DCIM/Camera",
                    MediaKind.Image,
                    100L,
                    1L,
                    1L,
                )
                val soId =
                    catalog.db.librarySourceQueries
                        .lastInsertedId()
                        .executeAsOne()
                val assetId = "p-$i"
                catalog.db.assetQueries.insert(assetId, soId, MediaKind.Image, i.toLong())
                assetId
            }
        }

    @Test
    fun `trashing more than 1000 phone items batches confirmations and stops on cancel`() =
        runTest {
            val seen = mutableListOf<Int>()

            val moved =
                trash.trash(photos(1_500), TrashMove.ToTrash) { batch ->
                    seen += batch.size
                    seen.size == 1 // Approve first batch of 1,000, cancel second batch of 500.
                }

            assertEquals(listOf(1_000, 500), seen)
            assertEquals(1_000, moved)
        }

    @Test
    fun `what Android deletes next comes first`() {
        photos(3)
        val now = Instant.parse("2026-12-29T09:00:00Z")
        media.inTrash =
            mapOf(1L to now + Duration.ofDays(12), 2L to now + Duration.ofDays(1), 3L to now + Duration.ofDays(29))

        assertEquals(listOf("p-2", "p-1", "p-3"), contents.items().map { it.id })
    }

    @Test
    fun `only what is in the trash can be deleted for good`() =
        runTest {
            val ids = photos(3)
            media.inTrash = mapOf(2L to Instant.EPOCH)
            val asked = mutableListOf<Long>()

            val deleted =
                trash.trash(ids, TrashMove.Delete) { files ->
                    asked += files.map { it.id }
                    true
                }

            assertEquals(listOf(2L), asked)
            assertEquals(1, deleted)
        }
}
