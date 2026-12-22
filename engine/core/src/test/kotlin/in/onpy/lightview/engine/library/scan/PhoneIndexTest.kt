// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.scan
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.browse.FakePhoneMedia
import `in`.onpy.lightview.engine.data.db.StorageFull
import `in`.onpy.lightview.engine.library.details.MetadataProcessor
import `in`.onpy.lightview.engine.library.folders.testFolders
import `in`.onpy.lightview.engine.media.tags.testJpeg
import `in`.onpy.lightview.engine.noZones
import `in`.onpy.lightview.engine.source.PhoneAccess
import `in`.onpy.lightview.engine.source.PhoneSource
import `in`.onpy.lightview.engine.source.Presence
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.testKept
import `in`.onpy.lightview.engine.work.Activity
import `in`.onpy.lightview.engine.work.OwnerReadGate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.time.Clock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PhoneIndexTest {
    private fun index(
        catalog: TestCatalog,
        media: FakePhoneMedia,
        gate: OwnerReadGate = OwnerReadGate(),
        changed: () -> Unit = {},
    ) = PhoneIndex(
        catalog.db,
        testFolders(catalog.db, catalog.choices().folders, phone = media).sources,
        MetadataProcessor(catalog.db, testKept(), catalog.choices().marks, noZones, keeps = false),
        Clock.systemUTC(),
        Activity(Clock.systemUTC()),
        gate,
        object : PhoneIndex.Effects {
            override fun changed(firstRead: Boolean) = changed()

            override fun storageFull(cause: StorageFull) = Unit
        },
    )

    @Test
    fun `a photo added on the phone is on the timeline with its details after one update`() =
        runTest {
            val catalog = TestCatalog()
            catalog.driver.execute(null, "UPDATE library_source SET on_phone = 1", 0)
            val media = FakePhoneMedia()
            media.add("DCIM/Camera", "a.jpg", testJpeg("2024:07:14 10:00:00"))
            var changed = 0
            val index = index(catalog, media, changed = { changed++ })
            index.update()
            changed = 0

            val added = media.add("Pictures/Screenshots", "b.jpg", testJpeg("2024:07:15 09:30:00"))
            index.update()

            val asset = assertNotNull(catalog.assetAt(added.toString()))
            assertNotNull(
                catalog.db.browseQueries
                    .details(asset.id)
                    .executeAsOne()
                    .local_date_time,
            )
            assertTrue(changed > 0, "what derives from the catalog is due")
        }

    @Test
    fun `an update waits while a read the user waits for runs, and goes on after it`() =
        runTest {
            val catalog = TestCatalog()
            catalog.driver.execute(null, "UPDATE library_source SET on_phone = 1", 0)
            val media = FakePhoneMedia()
            val added = media.add("DCIM/Camera", "a.jpg", testJpeg("2024:07:14 10:00:00"))
            val gate = OwnerReadGate()
            val read = CompletableDeferred<Unit>()
            launch { gate.reading { read.await() } }
            runCurrent()
            val index = index(catalog, media, gate)
            var goneOnDuringRead = false

            val update =
                launch {
                    index.update {
                        goneOnDuringRead = goneOnDuringRead || !read.isCompleted
                        true
                    }
                }
            // Indexing turns on just before the first file, so the update now stands before it.
            index.indexing.first { it }
            read.complete(Unit)
            update.join()

            assertFalse(goneOnDuringRead)
            assertNotNull(catalog.assetAt(added.toString()))
        }

    @Test
    fun `a photo deleted on the phone is hidden by its ID, with no walk of the folders`() =
        runTest {
            val catalog = TestCatalog()
            catalog.driver.execute(null, "UPDATE library_source SET on_phone = 1", 0)
            val media = FakePhoneMedia()
            val kept = media.add("DCIM/Camera", "a.jpg", testJpeg("2024:07:14 10:00:00"))
            val deleted = media.add("DCIM/Camera", "b.jpg", testJpeg("2024:07:15 09:30:00"))
            val index = index(catalog, media)
            index.update()
            val walks =
                catalog.db.scanRunQueries
                    .latest(catalog.sourceId)
                    .executeAsOne()
                    .id

            media.remove(deleted)
            index.update()

            fun hidden(id: Long) =
                catalog.db.sourceObjectQueries
                    .knownAt(catalog.sourceId, id.toString())
                    .executeAsOne()
                    .missing_since != null
            assertTrue(hidden(deleted))
            assertFalse(hidden(kept))
            assertEquals(
                walks,
                catalog.db.scanRunQueries
                    .latest(catalog.sourceId)
                    .executeAsOne()
                    .id,
            )
        }

    @Test
    fun `with no photo access an update hides nothing`() =
        runTest {
            val catalog = TestCatalog()
            catalog.driver.execute(null, "UPDATE library_source SET on_phone = 1", 0)
            val media = FakePhoneMedia()
            val ids =
                listOf(
                    media.add("DCIM/Camera", "a.jpg", testJpeg("2024:07:14 10:00:00")),
                    media.add("DCIM/Camera", "b.jpg", testJpeg("2024:07:15 09:30:00")),
                )
            val index = index(catalog, media)
            index.update()

            media.access = PhoneAccess.None

            assertEquals(SourceError.PermissionRevoked, index.update())
            assertIs<Presence.Unknown>(PhoneSource(media).probe(ids[0].toString()))
            for (id in ids) {
                val row =
                    catalog.db.sourceObjectQueries
                        .knownAt(catalog.sourceId, id.toString())
                        .executeAsOne()
                assertNull(row.missing_since)
            }
        }

    @Test
    fun `a refusal under partial access isn't lost access`() =
        runTest {
            val catalog = TestCatalog()
            catalog.driver.execute(null, "UPDATE library_source SET on_phone = 1", 0)
            val media = FakePhoneMedia()
            media.add("DCIM/Camera", "a.jpg", testJpeg("2024:07:14 10:00:00"))
            val index = index(catalog, media)
            index.update()

            media.picked = emptySet()
            media.refused = true

            assertEquals(SourceError.Unavailable, index.update())
        }

    @Test
    fun `reselecting under partial access discovers newly authorized older photos`() =
        runTest {
            val catalog = TestCatalog()
            catalog.driver.execute(null, "UPDATE library_source SET on_phone = 1", 0)
            val media = FakePhoneMedia()
            val older = media.add("DCIM/Camera", "old.jpg", testJpeg("2024:01:01 10:00:00"))
            val newer = media.add("DCIM/Camera", "new.jpg", testJpeg("2024:07:14 10:00:00"))
            media.access = PhoneAccess.Partial
            media.picked = setOf(newer)
            val index = index(catalog, media)
            index.update()
            assertNull(catalog.assetAt(older.toString()))

            media.picked = setOf(older, newer)
            index.update(reselected = true)

            assertNotNull(catalog.assetAt(older.toString()))
        }
}
