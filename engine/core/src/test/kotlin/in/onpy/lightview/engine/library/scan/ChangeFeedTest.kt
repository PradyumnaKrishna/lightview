// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.scan
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.data.db.ScanStatus
import `in`.onpy.lightview.engine.source.FakeMediaSource
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.crypt.CryptConfig
import `in`.onpy.lightview.engine.source.crypt.CryptKeys
import `in`.onpy.lightview.engine.source.crypt.CryptSource
import `in`.onpy.lightview.engine.source.crypt.NameCipher
import `in`.onpy.lightview.engine.source.drive.DrivePacer
import `in`.onpy.lightview.engine.source.drive.DriveSource
import `in`.onpy.lightview.engine.source.drive.FakeDrive
import `in`.onpy.lightview.engine.source.drive.Token
import `in`.onpy.lightview.engine.source.drive.TokenProvider
import kotlinx.coroutines.test.runTest
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChangeFeedTest {
    private val catalog = TestCatalog()
    private val scanner = Scanner(catalog.db, sweepGuard = SweepGuard(maxShare = 1.0))
    private val feed = Feed(catalog.db)
    private val folder =
        Files.createTempDirectory("drive").toFile().apply {
            resolve("2024").mkdirs()
            resolve("2024/a.jpg").writeBytes(ByteArray(100))
        }
    private val drive = FakeDrive(folder)
    private val tokens =
        object : TokenProvider {
            override fun token() = Token.Granted(drive.token)

            override fun invalidate(token: String) = Unit
        }
    private val source = DriveSource("root", tokens, drive.api, pacer = DrivePacer(sleep = {}))

    @AfterTest
    fun stop() {
        drive.close()
        folder.deleteRecursively()
    }

    private suspend fun walk(from: MediaSource = source) =
        assertEquals(ScanStatus.Complete, scanner.scan(catalog.sourceId, from).status)

    private fun file(locator: String) =
        catalog.db.sourceObjectQueries
            .knownAt(catalog.sourceId, locator)
            .executeAsOneOrNull()

    @Test
    fun `a file added in Drive shows after one feed read, and a read with nothing new is one request`() =
        runTest {
            walk()
            drive.add("2024/b.jpg", ByteArray(200))

            assertEquals(FeedReport.Read(added = 1, changed = 0, moved = 0), feed.follow(catalog.sourceId, source))
            assertNotNull(catalog.assetAt(drive.id("2024/b.jpg")))
            val before = drive.requests
            feed.follow(catalog.sourceId, source)
            assertEquals(1, drive.requests - before)
        }

    @Test
    fun `a walk notes a folder someone else shared, not one in a shared drive`() =
        runTest {
            suspend fun shared(): Boolean {
                walk()
                return catalog.db.librarySourceQueries
                    .byId(catalog.sourceId)
                    .executeAsOne()
                    .shared != 0L
            }
            assertFalse(shared())

            drive.ownedByMe = false
            assertTrue(shared())

            drive.sharedDrive = "drive1"
            assertFalse(shared())
        }

    @Test
    fun `a file added in a shared drive shows after one feed read`() =
        runTest {
            drive.sharedDrive = "team"
            walk()
            drive.add("2024/b.jpg", ByteArray(200))

            assertEquals(FeedReport.Read(added = 1, changed = 0, moved = 0), feed.follow(catalog.sourceId, source))
            assertEquals(FeedReport.Read(added = 0, changed = 0, moved = 0), feed.follow(catalog.sourceId, source))
        }

    @Test
    fun `a renamed file keeps its row under its new name`() =
        runTest {
            walk()
            val id = drive.id("2024/a.jpg")
            drive.move("2024/a.jpg", "2024/beach.jpg")

            feed.follow(catalog.sourceId, source)

            assertEquals("2024" to "beach.jpg", file(id)?.let { it.parent_path to it.name })
        }

    @Test
    fun `a file in a folder new to the library is found by listing that folder`() =
        runTest {
            walk()
            val id = drive.id("2024/a.jpg")
            drive.add("2025/trip/b.jpg", ByteArray(200))
            drive.move("2024/a.jpg", "2025/trip/a.jpg")

            feed.follow(catalog.sourceId, source)

            assertEquals("2025/trip", file(drive.id("2025/trip/b.jpg"))?.parent_path)
            assertEquals("2025/trip", file(id)?.parent_path)
        }

    @Test
    fun `a file removed from Drive stays until a complete walk finds it gone`() =
        runTest {
            walk()
            drive.remove("2024/a.jpg")

            feed.follow(catalog.sourceId, source)
            val afterFeed = catalog.visibleAssets()
            walk()

            assertEquals(1, afterFeed)
            assertEquals(0, catalog.visibleAssets())
        }

    @Test
    fun `a cursor Drive no longer takes makes a complete walk due, which gives a new one`() =
        runTest {
            walk()
            drive.add("2024/b.jpg", ByteArray(200))
            drive.expireCursors()

            assertEquals(FeedReport.Expired, feed.follow(catalog.sourceId, source))
            assertTrue(scanner.needsWalk(catalog.sourceId))
            walk()
            assertFalse(scanner.needsWalk(catalog.sourceId))
            assertIs<FeedReport.Read>(feed.follow(catalog.sourceId, source))
        }

    @Test
    fun `a change made while a walk runs is read after it, though the walk had listed its folder`() =
        runTest {
            var folders = 0
            scanner.scan(catalog.sourceId, source) { folders++ < 1 }
            drive.add("c.jpg", ByteArray(300))
            walk()

            assertNull(file(drive.id("c.jpg")))
            feed.follow(catalog.sourceId, source)
            assertNotNull(file(drive.id("c.jpg")))
        }

    @Test
    fun `a source without a feed is walked only`() =
        runTest {
            val local = FakeMediaSource().apply { put("2024/a.jpg") }
            walk(local)

            assertEquals(FeedReport.NoFeed, feed.follow(catalog.sourceId, local))
            assertFalse(feed.due(catalog.sourceId))
        }

    @Test
    fun `a crypt library places a change by its folder's ID and decrypts its name`() =
        runTest {
            val case = File(System.getProperty("lightview.crypt"), "standard")
            val config =
                assertIs<CryptConfig.Parsed.Valid>(
                    CryptConfig.parse(case.resolve("rclone.conf").readText()),
                ).config
            val names = NameCipher(CryptKeys.derive(config), config)
            val cipher = Files.createTempDirectory("crypt").toFile()
            case.resolve("cipher").copyRecursively(cipher)
            FakeDrive(cipher).use { drive ->
                val inner =
                    object : TokenProvider {
                        override fun token() = Token.Granted(drive.token)

                        override fun invalidate(token: String) = Unit
                    }
                val crypt = CryptSource(DriveSource("root", inner, drive.api, pacer = DrivePacer(sleep = {})), config)
                walk(crypt)

                // Names encrypt alike in every folder: the photo's ciphertext, copied into "sizes".
                fun encrypted(plain: String) =
                    cipher.walk().first { f ->
                        f.relativeTo(cipher).invariantSeparatorsPath.split('/').let { parts ->
                            parts.dropLast(1).map(names::decryptFolder) + names.decryptName(parts.last())
                        } == plain.split('/')
                    }
                val photo = encrypted("2024/Goa trip/IMG 0001.jpg")
                val sizes = encrypted("sizes").name
                drive.add("$sizes/${photo.name}", photo.readBytes())

                feed.follow(catalog.sourceId, crypt)

                val added = file(drive.id("$sizes/${photo.name}"))
                assertEquals("sizes" to "IMG 0001.jpg", added?.let { it.parent_path to it.name })
                assertEquals(100, added?.size)
            }
            cipher.deleteRecursively()
        }
}
