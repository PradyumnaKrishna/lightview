// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.browse.timeline

import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.library.scan.Sweep
import `in`.onpy.lightview.engine.source.MediaKind
import `in`.onpy.lightview.engine.source.TrashMove
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import java.time.Clock
import kotlin.test.Test
import kotlin.test.assertEquals

class PhoneTrashTest {
    @Test
    fun `trashing more than 1000 phone items batches confirmations and stops on cancel`() =
        runTest {
            val catalog = TestCatalog()
            catalog.driver.execute(null, "UPDATE library_source SET on_phone = 1", 0)
            val ids =
                catalog.db.transactionWithResult {
                    (1..1_500).map { i ->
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
            val trash = PhoneTrash(catalog.db, Sweep(catalog.db, Clock.systemUTC()), Dispatchers.Unconfined)
            val seen = mutableListOf<Int>()

            val moved =
                trash.trash(ids, TrashMove.ToTrash) { batch ->
                    seen += batch.size
                    seen.size == 1 // Approve first batch of 1,000, cancel second batch of 500.
                }

            assertEquals(listOf(1_000, 500), seen)
            assertEquals(1_000, moved)
        }
}
