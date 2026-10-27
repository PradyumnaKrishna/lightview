// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.user

import `in`.onpy.lightview.engine.FakeMediaSource
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.metadata.MetadataProcessor
import `in`.onpy.lightview.engine.metadata.testJpeg
import `in`.onpy.lightview.engine.noZones
import `in`.onpy.lightview.engine.scan.Scanner
import `in`.onpy.lightview.engine.testKept
import `in`.onpy.lightview.engine.testUser
import kotlinx.coroutines.test.runTest
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class UserDataTest {
    private val kept = testKept()
    private val user = testUser()
    private val source = FakeMediaSource()
    private val catalog = TestCatalog()
    private val choices = catalog.userData(user)

    private suspend fun scanAndProcess(on: TestCatalog = catalog, userData: UserData = choices) {
        Scanner(on.db).scan(on.sourceId, source)
        MetadataProcessor(
            on.db,
            kept,
            userData,
            noZones,
            deviceZone = ZoneOffset.UTC,
        ).process(on.sourceId, source, budget = null)
    }

    private fun fingerprintOf(locator: String, on: TestCatalog = catalog): Fingerprint {
        val id = on.assetAt(locator)!!.id
        return Fingerprint(
            on.db.assetMetadataQueries
                .fingerprintsOf(listOf(id))
                .executeAsOne()
                .fingerprint,
        )
    }

    private fun favorites(on: TestCatalog = catalog) =
        on.db.browseQueries
            .favorites()
            .executeAsList()
            .map { it.name }

    @Test
    fun `a mark survives a catalog rebuild without reading files`() =
        runTest {
            source.put("a.jpg", testJpeg("2025:07:14 18:32:10"))
            scanAndProcess()
            choices.mark(setOf(fingerprintOf("a.jpg")), Mark.Favorite, on = true)
            val opens = source.opens

            val rebuilt = TestCatalog()
            scanAndProcess(on = rebuilt, userData = rebuilt.userData(user))

            assertEquals(listOf("a.jpg"), favorites(on = rebuilt))
            assertEquals(opens, source.opens)
        }

    @Test
    fun `burst frames with the same size and time keep separate marks`() =
        runTest {
            val time = Instant.parse("2025-07-14T10:00:00Z")
            source.put("burst1.jpg", testJpeg("2025:07:14 10:00:00"), modifiedAt = time)
            source.put("burst2.jpg", testJpeg("2025:07:14 10:00:01"), modifiedAt = time)
            scanAndProcess()

            choices.mark(setOf(fingerprintOf("burst1.jpg")), Mark.Favorite, on = true)

            assertEquals(listOf("burst1.jpg"), favorites())
        }

    @Test
    fun `an edit in place carries choices to the new content and forgets the old`() =
        runTest {
            source.put("a.jpg", testJpeg("2025:07:14 18:32:10"))
            scanAndProcess()
            val before = fingerprintOf("a.jpg")
            choices.mark(setOf(before), Mark.Favorite, on = true)
            val album = choices.createAlbum(AlbumName.parse("Trip")!!)
            choices.addToAlbum(album, setOf(before))

            source.put("a.jpg", testJpeg("2025:07:14 18:32:11"), modifiedAt = Instant.parse("2025-08-01T00:00:00Z"))
            scanAndProcess()

            val after = fingerprintOf("a.jpg")
            assertNotEquals(before, after)
            assertEquals(listOf("a.jpg"), favorites())
            assertEquals(
                listOf("a.jpg"),
                catalog.db.browseQueries
                    .inAlbum(album)
                    .executeAsList()
                    .map { it.name },
            )
            assertEquals(
                listOf(after.hex),
                user.userQueries
                    .marks()
                    .executeAsList()
                    .map { it.fingerprint },
            )
        }

    @Test
    fun `a catalog from before fingerprints gains them from kept blocks without reading files`() =
        runTest {
            source.put("a.jpg", testJpeg("2025:07:14 18:32:10"))
            scanAndProcess()
            val expected = fingerprintOf("a.jpg")
            // What the schema 6 migration leaves for an asset processed before it.
            catalog.driver.execute(null, "UPDATE processing_state SET fingerprint = NULL", 0)
            val opens = source.opens

            scanAndProcess()

            assertEquals(expected, fingerprintOf("a.jpg"))
            assertEquals(opens, source.opens)
        }

    @Test
    fun `a mark that missed the catalog copy appears after syncing`() =
        runTest {
            source.put("a.jpg", testJpeg("2025:07:14 18:32:10"))
            scanAndProcess()
            // A crash after user.db committed, before the copy was updated.
            user.transaction {
                user.userQueries.putMark(fingerprintOf("a.jpg").hex, Mark.Favorite.dbValue, 0)
                user.userQueries.bumpGeneration()
            }

            assertEquals(UserData.MirrorSync.Refilled, choices.syncMirror())
            assertEquals(listOf("a.jpg"), favorites())
        }
}
