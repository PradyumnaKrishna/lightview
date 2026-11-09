// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup

import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class BackupCipherTest {
    // Cheap scrypt and small segments, so tests are quick and cross segment edges.
    private val passphrase = Passphrase.parse("123456789012345678901234567890")!!
    private val key = BackupKey.derive(passphrase, logN = COST)
    private val segment = 64

    private fun encrypt(plain: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        BackupCipher.encrypting(out, key, segment).use { it.write(plain) }
        return out.toByteArray()
    }

    private fun decrypt(sealed: ByteArray, typed: String = passphrase.digits): BackupCipher.Opened =
        BackupCipher.open(sealed.inputStream(), segment, COST) { salt, logN ->
            BackupKey.derive(Passphrase.parse(typed)!!, salt, logN)
        }

    @Test
    fun `a backup reads back as written, at a segment's edge too`() {
        for (size in listOf(0, 1, segment, 3 * segment, 3 * segment + 5)) {
            val plain = Random(size).nextBytes(size)
            val sealed = encrypt(plain)
            assertTrue(BackupCipher.isEncrypted(sealed))

            val opened = assertIs<BackupCipher.Opened.Open>(decrypt(sealed))
            assertContentEquals(plain, opened.stream.readBytes(), "size $size")
        }
    }

    @Test
    fun `a backup made by an earlier build still opens, typed with spaces as shown`() {
        val golden = javaClass.getResourceAsStream("/backup/golden.lvbackup")!!.readBytes()

        val opened = assertIs<BackupCipher.Opened.Open>(decrypt(golden, typed = "12345 67890 12345 67890 12345 67890"))
        assertEquals("Light View backup, format 1. ".repeat(6), opened.stream.readBytes().decodeToString())
    }

    @Test
    fun `a wrong passphrase is told apart from damage`() {
        assertEquals(BackupCipher.Opened.WrongPassphrase, decrypt(encrypt(ByteArray(100)), typed = "0".repeat(30)))
    }

    @Test
    fun `a header naming another scrypt cost is damage, never a huge allocation`() {
        val sealed = encrypt(ByteArray(10)).also { it[9] = 30 }

        assertEquals(BackupCipher.Opened.Damaged, decrypt(sealed))
    }

    @Test
    fun `a backup cut short, altered or extended fails instead of restoring part of it`() {
        val sealed = encrypt(Random(1).nextBytes(3 * segment))
        val cut = sealed.copyOf(sealed.size - (segment + 16))
        val altered = sealed.copyOf().also { it[it.size - 3] = (it[it.size - 3] + 1).toByte() }
        val alteredPrefix = sealed.copyOf().also { it[60] = (it[60] + 1).toByte() }
        val extended = sealed + byteArrayOf(0)

        for (damaged in listOf(cut, altered, alteredPrefix, extended)) {
            val opened = assertIs<BackupCipher.Opened.Open>(decrypt(damaged))
            assertFailsWith<IOException> { opened.stream.readBytes() }
        }
    }

    private companion object {
        const val COST = 4
    }
}
