// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source

import `in`.onpy.lightview.engine.crypt.CryptConfig
import `in`.onpy.lightview.engine.crypt.CryptSource
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class DriveSourceTest {
    private val case = File(javaClass.getResource("/crypt/standard")!!.toURI())
    private val drive = FakeDrive(case.resolve("cipher"))
    private val tokens =
        object : TokenProvider {
            var current = drive.token

            override fun token() = current

            override fun invalidate(token: String) {
                current = drive.token
            }
        }
    private val source = DriveSource("root", tokens, drive.api)

    @AfterTest
    fun stop() = drive.close()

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
    fun `Drive's refusals become the source's errors`() {
        val cases =
            listOf(
                (403 to "userRateLimitExceeded") to SourceError.RateLimited,
                (429 to "rateLimitExceeded") to SourceError.RateLimited,
                (403 to "insufficientFilePermissions") to SourceError.PermissionRevoked,
                (403 to "downloadQuotaExceeded") to SourceError.ReadFailed,
                (500 to "backendError") to SourceError.Unknown,
            )
        for ((answer, error) in cases) {
            drive.failures += answer
            assertEquals(Listing.Failed(error), source.list(source.root), "$answer")
        }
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
