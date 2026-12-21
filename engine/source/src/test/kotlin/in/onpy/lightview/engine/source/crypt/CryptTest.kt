// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source.crypt
import `in`.onpy.lightview.engine.source.CRYPT_BLOCK_SIZE
import `in`.onpy.lightview.engine.source.Listing
import `in`.onpy.lightview.engine.source.LocalFolderSource
import `in`.onpy.lightview.engine.source.ReadPattern
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.SourceFile
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class CryptTest {
    private val cases = File(System.getProperty("lightview.crypt"))

    private class Case(dir: File) {
        val config = assertIs<CryptConfig.Parsed.Valid>(CryptConfig.parse(dir.resolve("rclone.conf").readText())).config
        val keys = CryptKeys.derive(config)
        val cipher = dir.resolve("cipher")

        val manifest =
            dir.resolve("manifest.tsv").readLines().associate { line ->
                line.split('\t').let { (path, size, sha) -> path to (size.toLong() to sha) }
            }
    }

    private fun case(name: String) = Case(cases.resolve(name))

    @Test
    fun `crypt's block is the size the kept store and fingerprints count in`() {
        assertEquals(CRYPT_BLOCK_SIZE, ContentCipher.BLOCK)
    }

    @Test
    fun `names decrypt in every mode`() {
        for (name in listOf("standard", "base64", "obfuscate", "off")) {
            val case = case(name)
            val names = NameCipher(case.keys, case.config)
            val plain =
                case.cipher
                    .walk()
                    .filter { it.isFile }
                    .map { file ->
                        val segments = file.relativeTo(case.cipher).path.split('/')
                        (segments.dropLast(1).map { names.decryptFolder(it) } + names.decryptName(segments.last()))
                            .joinToString("/")
                    }.toSet()

            assertEquals(case.manifest.keys, plain, name)
        }
    }

    @Test
    fun `contents decrypt to the original bytes, at any offset`() {
        for (name in listOf("standard", "base64", "obfuscate", "off")) {
            val case = case(name)
            val names = NameCipher(case.keys, case.config)
            for (file in case.cipher.walk().filter { it.isFile }) {
                val segments = file.relativeTo(case.cipher).path.split('/')
                val path =
                    (
                        segments
                            .dropLast(
                                1,
                            ).map { names.decryptFolder(it) } + names.decryptName(segments.last())
                    ).joinToString("/")
                val plain = ContentCipher(case.keys).open(LocalFile(file.readBytes()))
                val out = readAll(plain)

                assertEquals(case.manifest.getValue(path), out.size.toLong() to sha256(out), "$name: $path")
            }
        }
    }

    @Test
    fun `a damaged block fails as corrupt, never as wrong bytes`() {
        val case = case("standard")
        val name = NameCipher(case.keys, case.config)
        val file = case.cipher.walk().first { it.isFile && name.decryptName(it.name) == "140000.bin" }
        val bytes = file.readBytes().also { it[32 + 65552 + 100] = (it[32 + 65552 + 100] + 1).toByte() }
        val plain = ContentCipher(case.keys).open(LocalFile(bytes))

        plain.read(0, ByteBuffer.allocate(100))
        val failure = assertFailsWith<SourceException> { plain.read(70_000, ByteBuffer.allocate(100)) }
        assertEquals(SourceError.Corrupt, failure.error)
    }

    @Test
    fun `a crypt source lists plain names and sizes and reads plaintext`() {
        val case = case("standard")
        val source = CryptSource(LocalFolderSource(case.cipher.toPath()), case.config, case.keys)
        val found = mutableMapOf<String, Pair<Long, String>>()
        val dirs = ArrayDeque(listOf(source.root))
        while (dirs.isNotEmpty()) {
            val listing = assertIs<Listing.Listed>(source.list(dirs.removeFirst()))
            dirs += listing.dirs
            for (entry in listing.files) {
                val path = if (entry.parentPath.isEmpty()) entry.name else "${entry.parentPath}/${entry.name}"
                val bytes =
                    source.open(entry.locator, ReadPattern.Ranges).use(::readAll)
                found[path] = entry.size to sha256(bytes)
            }
        }

        assertEquals(case.manifest, found)
    }

    // With the wrong keys no name decrypts; an empty listing would hide the whole library.
    @Test
    fun `a folder read with the wrong keys fails rather than looking empty`() {
        val case = case("standard")
        val wrong = case.config.copy(password = "not the password")
        val source = CryptSource(LocalFolderSource(case.cipher.toPath()), wrong)

        assertEquals(Listing.Failed(SourceError.KeyMismatch), source.list(source.root))
    }

    /** The whole file, in odd-sized reads, so they cross block edges. */
    private fun readAll(file: SourceFile): ByteArray {
        val out = ByteArray(file.size.toInt())
        var position = 0
        while (position < out.size) {
            position += file.read(position.toLong(), ByteBuffer.wrap(out, position, minOf(1000, out.size - position)))
        }
        return out
    }

    private class LocalFile(private val bytes: ByteArray) : SourceFile {
        override val size = bytes.size.toLong()

        override fun read(position: Long, dst: ByteBuffer): Int {
            if (position >= size) return -1
            val count = minOf(dst.remaining().toLong(), size - position).toInt()
            dst.put(bytes, position.toInt(), count)
            return count
        }

        override fun close() = Unit
    }

    private fun sha256(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
            "%02x".format(it)
        }
}
