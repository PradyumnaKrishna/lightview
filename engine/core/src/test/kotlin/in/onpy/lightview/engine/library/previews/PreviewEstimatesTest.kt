// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.previews

import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.browse.FakePhoneMedia
import `in`.onpy.lightview.engine.common.Today
import `in`.onpy.lightview.engine.library.details.MetadataProcessor
import `in`.onpy.lightview.engine.library.scan.Scanner
import `in`.onpy.lightview.engine.library.scan.SweepGuard
import `in`.onpy.lightview.engine.media.tags.testJpeg
import `in`.onpy.lightview.engine.noZones
import `in`.onpy.lightview.engine.source.PhoneSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class PreviewEstimatesTest {
    @Test
    fun `the phone's own photos are not counted as previews to download`() =
        runTest {
            val h = PipelineHarness()
            h.source.put("a.jpg")
            h.list()
            h.readDetails()
            val phoneId =
                h.catalog.db.transactionWithResult {
                    h.catalog.db.librarySourceQueries
                        .insert("phone", "", "phone", 1)
                    h.catalog.db.librarySourceQueries
                        .lastInsertedId()
                        .executeAsOne()
                }
            val media = FakePhoneMedia()
            media.add("DCIM/Camera", "IMG_1.jpg", testJpeg("2024:05:01 10:00:00"))
            Scanner(h.catalog.db, sweepGuard = SweepGuard.PROBES_ONLY).scan(phoneId, PhoneSource(media))
            MetadataProcessor(h.catalog.db, h.kept, h.catalog.choices(h.user).marks, noZones, keeps = false)
                .process(phoneId, PhoneSource(media), budget = null)

            val all =
                PreviewEstimates(h.catalog.db, h.kept, Today(h.clock), Dispatchers.Unconfined)
                    .all(dailyLimit = null)
                    .single { it.scope == PreviewScope.All }

            assertEquals(1, all.items)
        }
}
