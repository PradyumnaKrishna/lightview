// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.user

import `in`.onpy.lightview.engine.FakeMediaSource
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.metadata.testJpeg
import `in`.onpy.lightview.engine.noZones
import `in`.onpy.lightview.engine.readDetails
import `in`.onpy.lightview.engine.scan.Scanner
import `in`.onpy.lightview.engine.testKept
import `in`.onpy.lightview.engine.testUser
import kotlinx.coroutines.test.runTest
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class UserStateTest {
    private val source = FakeMediaSource()

    /** A fresh install: new catalog, kept and user stores, indexing [source]. */
    private inner class Install {
        val catalog = TestCatalog()
        val user = testUser()
        val choices = catalog.userData(user)

        suspend fun index() {
            Scanner(catalog.db).scan(catalog.sourceId, source)
            readDetails(catalog, source, user = choices)
        }

        fun fingerprintOf(locator: String) =
            Fingerprint(
                catalog.db.assetMetadataQueries
                    .fingerprintsOf(
                        listOf(catalog.assetAt(locator)!!.id),
                    ).executeAsOne()
                    .fingerprint,
            )

        fun export() = UserStateFile.encode(choices.snapshot(), emptyMap(), Instant.EPOCH)

        fun import(text: String) =
            choices.merge(assertIs<UserStateFile.Decoded.Valid>(UserStateFile.decode(text)).state)
    }

    @Test
    fun `an export restores choices on a new install, before and after indexing`() =
        runTest {
            source.put("a.jpg", testJpeg("2025:07:14 18:32:10"))
            source.put("b.jpg", testJpeg("2025:07:15 09:00:00"))
            val old = Install()
            old.index()
            old.choices.mark(setOf(old.fingerprintOf("a.jpg")), Mark.Hidden, on = true)
            val album = old.choices.createAlbum(AlbumName.parse("Goa")!!)
            old.choices.addToAlbum(album, setOf(old.fingerprintOf("b.jpg")))

            // Imported first thing after reinstalling: nothing is indexed yet.
            val fresh = Install()
            val report = fresh.import(old.export())
            fresh.index()

            assertEquals(2, report.waiting)
            assertEquals(
                listOf("a.jpg"),
                fresh.catalog.db.browseQueries
                    .scoped("hidden", null, null, null, Long.MAX_VALUE, 0)
                    .executeAsList()
                    .map { it.name },
            )
            assertEquals(
                listOf("b.jpg"),
                fresh.catalog.db.browseQueries
                    .scoped("", null, null, album, Long.MAX_VALUE, 0)
                    .executeAsList()
                    .map { it.name },
            )
        }

    @Test
    fun `importing the same file twice adds nothing the second time`() =
        runTest {
            source.put("a.jpg", testJpeg("2025:07:14 18:32:10"))
            val install = Install()
            install.index()
            install.choices.mark(setOf(install.fingerprintOf("a.jpg")), Mark.Favorite, on = true)
            val exported = install.export()

            val report = install.import(exported)

            assertEquals(UserData.MergeReport(0, 0, 0, matched = 1, waiting = 0), report)
        }

    @Test
    fun `a malformed entry is skipped and the rest imported`() {
        val good = "a".repeat(64)
        val text =
            """{"format": "lightview-user-state", "version": 1, "marks": [
                {"fingerprint": "$good", "kind": "favorite", "markedAt": 1},
                {"fingerprint": "not-a-fingerprint", "kind": "favorite", "markedAt": 1},
                {"fingerprint": "$good", "kind": "starred", "markedAt": 1}]}"""

        val decoded = assertIs<UserStateFile.Decoded.Valid>(UserStateFile.decode(text))

        assertEquals(listOf(MarkEntry(Fingerprint(good), Mark.Favorite, 1)), decoded.state.marks)
        assertEquals(2, decoded.skipped)
    }

    @Test
    fun `an export from the previous app imports`() {
        val text = """{"format": "lumavault-user-state", "version": 1, "marks": [
            {"fingerprint": "${"a".repeat(64)}", "kind": "favorite", "markedAt": 1}]}"""

        val decoded = assertIs<UserStateFile.Decoded.Valid>(UserStateFile.decode(text))

        assertEquals(1, decoded.state.marks.size)
    }

    @Test
    fun `a file from a newer version is refused`() {
        assertIs<UserStateFile.Decoded.Invalid>(
            UserStateFile.decode("""{"format": "lightview-user-state", "version": 2}"""),
        )
    }
}
