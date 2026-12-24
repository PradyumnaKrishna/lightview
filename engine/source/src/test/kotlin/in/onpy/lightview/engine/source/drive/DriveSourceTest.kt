// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source.drive

import `in`.onpy.lightview.engine.source.Listing
import `in`.onpy.lightview.engine.source.Presence
import `in`.onpy.lightview.engine.source.ReadPattern
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.SourceFile
import `in`.onpy.lightview.engine.source.crypt.CryptConfig
import `in`.onpy.lightview.engine.source.crypt.CryptSource
import okhttp3.OkHttpClient
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.security.MessageDigest
import java.time.Duration
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DriveSourceTest {
    private val case = File(System.getProperty("lightview.crypt"), "standard")
    private val drive = FakeDrive(case.resolve("cipher"))
    private val tokens =
        object : TokenProvider {
            var current = drive.token

            override fun token() = Token.Granted(current)

            override fun invalidate(token: String) {
                current = drive.token
            }
        }
    private val source = DriveSource("root", tokens, drive.api, pacer = DrivePacer(sleep = {}))

    @AfterTest
    fun stop() = drive.close()

    @Test
    fun `an account's picture comes at a sharp size, and only from Google`() {
        val picture = DrivePicture(tokens, drive.api, DrivePacer(sleep = {}))
        assertEquals("/drive/v3/photo=s192-c", picture.fetch()?.decodeToString())

        drive.photoLink = "https://example.com/photo=s64"

        assertNull(picture.fetch())
    }

    @Test
    fun `an encrypted Drive folder lists and reads as the plain library`() {
        val config =
            assertIs<CryptConfig.Parsed.Valid>(
                CryptConfig.parse(case.resolve("rclone.conf").readText()),
            ).config
        val crypt = CryptSource(source, config)
        val found = mutableMapOf<String, String>()
        val dirs = ArrayDeque(listOf(crypt.root))
        while (dirs.isNotEmpty()) {
            val listing = assertIs<Listing.Listed>(crypt.list(dirs.removeFirst()))
            dirs += listing.dirs
            for (entry in listing.files) {
                val path = if (entry.parentPath.isEmpty()) entry.name else "${entry.parentPath}/${entry.name}"
                found[path] = crypt.open(entry.locator, ReadPattern.Sequential).use { sha256(readAll(it)) }
            }
        }

        val manifest =
            case
                .resolve(
                    "manifest.tsv",
                ).readLines()
                .associate { it.split('\t').let { (p, _, sha) -> p to sha } }
        assertEquals(manifest, found)
    }

    @Test
    fun `a read is right even when the server ignores the range, and costs what the network delivered`() {
        val config =
            assertIs<CryptConfig.Parsed.Valid>(
                CryptConfig.parse(case.resolve("rclone.conf").readText()),
            ).config
        val crypt = CryptSource(source, config)
        val entry =
            generateSequence(listOf(crypt.root)) { dirs ->
                dirs
                    .flatMap {
                        (crypt.list(it) as Listing.Listed).dirs
                    }.ifEmpty { null }
            }.flatten()
                .flatMap { (crypt.list(it) as Listing.Listed).files }
                .first { it.name == "140000.bin" }
        val expected = crypt.open(entry.locator, ReadPattern.Ranges).use { readAll(it) }
        drive.ignoreRanges = true

        crypt.open(entry.locator, ReadPattern.Ranges).use { file ->
            val tail = ByteArray(100).also { file.read(70_000, ByteBuffer.wrap(it)) }
            assertEquals(expected.copyOfRange(70_000, 70_100).toList(), tail.toList())
            // The header and the whole encrypted block holding byte 70,000.
            assertTrue(file.bytesReceived!! >= 32 + 65_552, "received ${file.bytesReceived}")
        }
    }

    @Test
    fun `a brief refusal is retried, and one that persists becomes the source's error`() {
        drive.failures += 429 to "rateLimitExceeded"
        drive.failures += 503 to "backendError"
        assertIs<Listing.Listed>(source.list(source.root))

        val cases =
            listOf(
                (403 to "userRateLimitExceeded") to SourceError.RateLimited,
                (429 to "rateLimitExceeded") to SourceError.RateLimited,
                (500 to "backendError") to SourceError.Unavailable,
                (400 to "badRequest") to SourceError.Unknown,
                (403 to "insufficientFilePermissions") to SourceError.PermissionRevoked,
                (403 to "downloadQuotaExceeded") to SourceError.ReadFailed,
            )
        for ((answer, error) in cases) {
            repeat(10) { drive.failures += answer } // more than the pacer retries
            val fresh = DriveSource("root", tokens, drive.api, pacer = DrivePacer(sleep = {}))
            assertEquals(Listing.Failed(error), fresh.list(fresh.root), "$answer")
            drive.failures.clear()
        }
    }

    @Test
    fun `reading a file whole takes one request for its blocks, the header with them`() {
        val config =
            assertIs<CryptConfig.Parsed.Valid>(
                CryptConfig.parse(case.resolve("rclone.conf").readText()),
            ).config
        val crypt = CryptSource(source, config)
        val sizes = assertIs<Listing.Listed>(crypt.list(crypt.root)).dirs.single { it.path == "sizes" }
        val entry = assertIs<Listing.Listed>(crypt.list(sizes)).files.single { it.name == "140000.bin" }
        val before = drive.requests

        crypt.open(entry.locator).use { readAll(it) }

        // One for the file's size, one for the header and all three blocks.
        assertEquals(2, drive.requests - before)
    }

    @Test
    fun `a read that receives nothing for the stall limit fails as its file's`() {
        val impatient =
            DriveSource(
                "root",
                tokens,
                drive.api,
                client = OkHttpClient.Builder().readTimeout(Duration.ofMillis(200)).build(),
                pacer = DrivePacer(sleep = {}),
            )
        val entry = assertIs<Listing.Listed>(impatient.list(impatient.root)).files.first()
        drive.mediaDelayMillis = 2_000

        val failure =
            assertFailsWith<SourceException> {
                impatient.open(entry.locator).use { it.read(0, ByteBuffer.allocate(16)) }
            }

        assertEquals(SourceError.ReadFailed, failure.error)
    }

    @Test
    fun `a file moved out of the library folder is gone from it, though Drive still has it`() {
        val myDrive = Files.createTempDirectory("mydrive").toFile()
        myDrive.resolve("Library/2024").mkdirs()
        myDrive.resolve("Library/2024/a.jpg").writeBytes(ByteArray(10))
        myDrive.resolve("Library/2024/b.jpg").writeBytes(ByteArray(10))
        myDrive.resolve("Elsewhere").mkdirs()
        FakeDrive(myDrive).use { drive ->
            val tokens =
                object : TokenProvider {
                    override fun token() = Token.Granted(drive.token)

                    override fun invalidate(token: String) = Unit
                }
            val everything = DriveSource("root", tokens, drive.api, pacer = DrivePacer(sleep = {}))
            val library =
                assertIs<Listing.Listed>(
                    everything.list(everything.root),
                ).dirs.single { it.path == "Library" }
            val source = DriveSource(library.id, tokens, drive.api, pacer = DrivePacer(sleep = {}))
            val year = assertIs<Listing.Listed>(source.list(source.root)).dirs.single()
            val (a, b) = assertIs<Listing.Listed>(source.list(year)).files.sortedBy { it.name }

            drive.move("Library/2024/b.jpg", "Elsewhere/b.jpg")

            assertEquals(Presence.Present, source.probe(a.locator))
            assertEquals(Presence.Gone, source.probe(b.locator))
        }
        myDrive.deleteRecursively()
    }

    @Test
    fun `a file with several parents is present when any of them leads into the library folder`() {
        val myDrive = Files.createTempDirectory("mydrive").toFile()
        myDrive.resolve("Library/2024").mkdirs()
        myDrive.resolve("Library/2024/a.jpg").writeBytes(ByteArray(10))
        myDrive.resolve("Elsewhere").mkdirs()
        FakeDrive(myDrive).use { drive ->
            val tokens =
                object : TokenProvider {
                    override fun token() = Token.Granted(drive.token)

                    override fun invalidate(token: String) = Unit
                }
            // An old Drive file in two folders, the one outside the library listed first.
            drive.addParent("Library/2024/a.jpg", "Elsewhere")
            val source = DriveSource(drive.id("Library"), tokens, drive.api, pacer = DrivePacer(sleep = {}))

            assertEquals(Presence.Present, source.probe(drive.id("Library/2024/a.jpg")))
        }
        myDrive.deleteRecursively()
    }

    @Test
    fun `an expired token is replaced once, and a missing file is gone`() {
        tokens.current = "expired"

        assertIs<Listing.Listed>(source.list(source.root))
        assertEquals(Presence.Gone, source.probe("no-such-id"))
    }

    private fun readAll(file: SourceFile): ByteArray {
        val out = ByteArray(file.size.toInt())
        var position = 0
        while (position <
            out.size
        ) {
            position += file.read(position.toLong(), ByteBuffer.wrap(out, position, out.size - position))
        }
        return out
    }

    private fun sha256(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
            "%02x".format(it)
        }
}
