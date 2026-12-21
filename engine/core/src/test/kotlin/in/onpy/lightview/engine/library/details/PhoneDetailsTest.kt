// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.details

import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.browse.FakePhoneMedia
import `in`.onpy.lightview.engine.data.choices.Mark
import `in`.onpy.lightview.engine.library.scan.Scanner
import `in`.onpy.lightview.engine.library.scan.SweepGuard
import `in`.onpy.lightview.engine.media.tags.testJpeg
import `in`.onpy.lightview.engine.noZones
import `in`.onpy.lightview.engine.source.PhoneSource
import `in`.onpy.lightview.engine.testKept
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PhoneDetailsTest {
    @Test
    fun `a photo on the phone reads as the same content as in Drive, and nothing of it is kept`() =
        runTest {
            val photo = testJpeg("2024:07:14 10:00:00", offset = "+02:00")

            val phone = TestCatalog()
            val kept = testKept()
            val media = FakePhoneMedia()
            val id = media.add("DCIM/Camera", "a.jpg", photo)
            Scanner(phone.db, sweepGuard = SweepGuard.PROBES_ONLY).scan(phone.sourceId, PhoneSource(media))
            MetadataProcessor(phone.db, kept, phone.choices().marks, noZones, keeps = false)
                .process(phone.sourceId, PhoneSource(media), budget = null)

            val drive = PipelineHarness()
            drive.source.put("2024/a.jpg", photo)
            drive.list()
            drive.readDetails()

            fun details(catalog: TestCatalog, locator: String) =
                catalog.db.browseQueries
                    .details(catalog.assetAt(locator)!!.id)
                    .executeAsOne()
            val onPhone = details(phone, id.toString())
            val inDrive = details(drive.catalog, "2024/a.jpg")
            assertNotNull(onPhone.fingerprint)
            assertEquals(inDrive.fingerprint, onPhone.fingerprint)
            assertEquals(inDrive.local_date_time, onPhone.local_date_time)
            assertNull(kept.fingerprint(onPhone.locator + "|" + photo.size + "|" + onPhone.modified_at))
        }

    @Test
    fun `archiving leaves the phone's own photos alone`() =
        runTest {
            val phone = TestCatalog()
            phone.driver.execute(null, "UPDATE library_source SET on_phone = 1", 0)
            val media = FakePhoneMedia()
            val id = media.add("DCIM/Camera", "a.jpg", testJpeg("2024:07:14 10:00:00"))
            Scanner(phone.db, sweepGuard = SweepGuard.PROBES_ONLY).scan(phone.sourceId, PhoneSource(media))
            val user = phone.choices()
            MetadataProcessor(phone.db, testKept(), user.marks, noZones, keeps = false)
                .process(phone.sourceId, PhoneSource(media), budget = null)

            val change = user.marks.setMark(listOf(phone.assetAt(id.toString())!!.id), Mark.Archived, on = true)

            assertTrue(change.changed.isEmpty() && change.notReady.isEmpty())
        }

    @Test
    fun `pending phone photos add no download bytes to the details estimate`() =
        runTest {
            val phone = TestCatalog()
            phone.driver.execute(null, "UPDATE library_source SET on_phone = 1", 0)
            val media = FakePhoneMedia()
            media.add("DCIM/Camera", "a.jpg", testJpeg("2024:07:14 10:00:00"))
            Scanner(phone.db, sweepGuard = SweepGuard.PROBES_ONLY).scan(phone.sourceId, PhoneSource(media))

            assertEquals(0L, phone.db.detailsDownloadBytes())
        }
}
