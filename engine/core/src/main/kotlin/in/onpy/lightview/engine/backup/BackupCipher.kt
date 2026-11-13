// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup

import `in`.onpy.lightview.engine.io.readBytesUpTo
import org.bouncycastle.crypto.generators.SCrypt
import java.io.DataInputStream
import java.io.EOFException
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.zip.ZipException
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The user's backup passphrase: [LENGTH] characters of Crockford's base32 (digits and
 * letters, without I, L, O and U), about 120 bits, shown in groups of four. It is the only
 * form ever derived ([text], upper case), so its strength is what the check value and
 * Drive's keyring rely on. Typed text is parsed once, at the boundary ([parse]): case,
 * spaces and dashes don't matter, and O, I and L are read as 0, 1 and 1.
 *
 * Passphrases made before letters were used (30 ASCII digits, about 100 bits) are still
 * accepted and derive as they always did.
 */
@JvmInline
value class Passphrase private constructor(val text: String) {
    override fun toString() = "Passphrase(…)"

    companion object {
        const val LENGTH = 24

        const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"

        private const val LEGACY_DIGITS = 30

        fun parse(text: String): Passphrase? {
            val bare = text.filterNot { it == ' ' || it == '-' }
            if (bare.length == LEGACY_DIGITS && bare.all { it in '0'..'9' }) return Passphrase(bare)
            val normal =
                bare
                    .uppercase()
                    .map {
                        when (it) {
                            'O' -> '0'
                            'I', 'L' -> '1'
                            else -> it
                        }
                    }.joinToString("")
            return normal.takeIf { n -> n.length == LENGTH && n.all { it in ALPHABET } }?.let(::Passphrase)
        }

        /** Drawn again until [isStrong], which costs under one bit of entropy. */
        fun random(): Passphrase {
            val random = SecureRandom()
            while (true) {
                val drawn = Passphrase((1..LENGTH).map { ALPHABET[random.nextInt(ALPHABET.length)] }.joinToString(""))
                if (drawn.isStrong()) return drawn
            }
        }

        private const val DISTINCT = 11

        private const val RUN = 4
    }

    /**
     * Whether this passphrase may be set anew: of the current form, with at least [DISTINCT]
     * distinct characters, and no [RUN] in a row alike or following on in [ALPHABET] (up or
     * down). Asked only of new passphrases, never when opening data: an older one, the
     * 30-digit form included, still opens what it made.
     */
    fun isStrong(): Boolean {
        if (text.length != LENGTH || text.any { it !in ALPHABET }) return false
        if (text.toSet().size < DISTINCT) return false
        val steps = text.zipWithNext { a, b -> ALPHABET.indexOf(b) - ALPHABET.indexOf(a) }
        return steps.windowed(RUN - 1).none { w -> w.all { it == 0 } || w.all { it == 1 } || w.all { it == -1 } }
    }
}

/** Derived once and kept under the Keystore, so backups need no prompt; a restore derives it again. */
class BackupKey internal constructor(internal val bytes: ByteArray, val salt: ByteArray, val logN: Int) {
    companion object {
        /** scrypt's cost: N = 2^16, r = 8, p = 1, about 64 MB and a second on a phone. */
        const val LOG_N = 16

        fun derive(passphrase: Passphrase, salt: ByteArray = random(SALT_BYTES), logN: Int = LOG_N): BackupKey =
            BackupKey(SCrypt.generate(passphrase.text.toByteArray(), salt, 1 shl logN, 8, 1, KEY_BYTES), salt, logN)

        fun decode(kept: ByteArray): BackupKey =
            BackupKey(
                kept.copyOfRange(SALT_BYTES + 1, kept.size),
                kept.copyOfRange(0, SALT_BYTES),
                kept[SALT_BYTES].toInt(),
            )
    }

    fun encode(): ByteArray = salt + byteArrayOf(logN.toByte()) + bytes

    fun sameAs(other: BackupKey): Boolean =
        logN == other.logN && salt.contentEquals(other.salt) && MessageDigest.isEqual(bytes, other.bytes)
}

/**
 * Streaming, so a backup of gigabytes needs no more memory than one segment.
 *
 * The format, after Tink's streaming AEAD (the STREAM construction):
 * - a header: `LVBACKUP`, version 1, scrypt's logN, its 16-byte salt, a 32-byte file
 *   salt, a 7-byte nonce prefix, and a 16-byte check that tells a wrong passphrase from
 *   a damaged file;
 * - the body in segments of [SEGMENT] bytes, each AES-256-GCM under a key derived for
 *   this file (HKDF-SHA256 of the user key, the file salt and the header), with nonce
 *   prefix ‖ segment number ‖ last-segment flag. A last segment is always written, even
 *   empty, so a truncated, reordered or altered file fails as [Opened.Damaged].
 *
 * A file without the magic is an unencrypted backup (the user's choice) and is read as it is.
 */
object BackupCipher {
    fun isEncrypted(head: ByteArray): Boolean = head.size >= MAGIC.size && head.copyOf(MAGIC.size).contentEquals(MAGIC)

    fun encrypting(out: OutputStream, key: BackupKey, segment: Int = SEGMENT): OutputStream {
        val fileSalt = random(FILE_SALT_BYTES)
        val prefix = random(PREFIX_BYTES)
        val header = MAGIC + byteArrayOf(VERSION, key.logN.toByte()) + key.salt + fileSalt + prefix
        val full = header + check(key.bytes, fileSalt)
        out.write(full)
        return Encrypting(out, fileKey(key.bytes, fileSalt, header), prefix, segment)
    }

    sealed interface Opened {
        data class Open(val stream: InputStream, val key: BackupKey) : Opened

        data object Locked : Opened

        /** The passphrase doesn't match this backup; nothing was read past the header. */
        data object WrongPassphrase : Opened

        data object Damaged : Opened
    }

    /** The stream it gives throws [java.io.IOException] if the body proves damaged later. */
    fun open(
        input: InputStream,
        segment: Int = SEGMENT,
        cost: Int = BackupKey.LOG_N,
        keyFor: (salt: ByteArray, logN: Int) -> BackupKey?,
    ): Opened {
        val data = DataInputStream(input)
        val header = ByteArray(HEADER_BYTES)
        val check = ByteArray(CHECK_BYTES)
        try {
            data.readFully(header)
            data.readFully(check)
        } catch (_: EOFException) {
            return Opened.Damaged
        }
        if (!isEncrypted(header) || header[MAGIC.size] != VERSION) return Opened.Damaged
        val logN = header[MAGIC.size + 1].toInt()
        // Read from the file: any other cost is damage, never memory scrypt would try to take.
        if (logN != cost) return Opened.Damaged
        var at = MAGIC.size + 2
        val salt = header.copyOfRange(at, at + SALT_BYTES).also { at += SALT_BYTES }
        val fileSalt = header.copyOfRange(at, at + FILE_SALT_BYTES).also { at += FILE_SALT_BYTES }
        val prefix = header.copyOfRange(at, at + PREFIX_BYTES)
        val key = keyFor(salt, logN) ?: return Opened.Locked
        if (!MessageDigest.isEqual(check, check(key.bytes, fileSalt))) return Opened.WrongPassphrase
        return Opened.Open(Decrypting(data, fileKey(key.bytes, fileSalt, header), prefix, segment), key)
    }

    private class Encrypting(
        out: OutputStream,
        private val key: SecretKeySpec,
        private val prefix: ByteArray,
        segment: Int,
    ) : FilterOutputStream(out) {
        private val buffer = ByteArray(segment)
        private var filled = 0
        private var index = 0
        private var closed = false

        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            var from = off
            var left = len
            while (left > 0) {
                // A full segment goes out only once more follows, so the last is always flagged.
                if (filled == buffer.size) emit(last = false)
                val n = minOf(left, buffer.size - filled)
                System.arraycopy(b, from, buffer, filled, n)
                filled += n
                from += n
                left -= n
            }
        }

        override fun flush() = out.flush()

        override fun close() {
            if (closed) return
            closed = true
            emit(last = true)
            out.close()
        }

        private fun emit(last: Boolean) {
            out.write(cipher(Cipher.ENCRYPT_MODE, key, prefix, index++, last).doFinal(buffer, 0, filled))
            filled = 0
        }
    }

    private class Decrypting(
        private val input: DataInputStream,
        private val key: SecretKeySpec,
        private val prefix: ByteArray,
        segment: Int,
    ) : InputStream() {
        private val sealed = segment + TAG_BYTES

        /** The next sealed segment, read ahead to tell whether the current one is the last. */
        private var next: ByteArray? = read(sealed)
        private var plain = ByteArray(0)
        private var at = 0
        private var index = 0
        private var ended = false

        override fun read(): Int {
            if (!fill()) return -1
            return plain[at++].toInt() and 0xff
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (!fill()) return -1
            val n = minOf(len, plain.size - at)
            System.arraycopy(plain, at, b, off, n)
            at += n
            return n
        }

        private fun fill(): Boolean {
            while (at == plain.size) {
                if (ended) return false
                val current = next ?: throw ZipException("The backup is cut short")
                next = read(sealed)
                val last = next == null
                plain =
                    try {
                        cipher(Cipher.DECRYPT_MODE, key, prefix, index++, last).doFinal(current)
                    } catch (e: AEADBadTagException) {
                        throw ZipException("The backup is damaged").apply { initCause(e) }
                    }
                at = 0
                ended = last
            }
            return true
        }

        private fun read(n: Int): ByteArray? = input.readBytesUpTo(n).takeIf { it.isNotEmpty() }

        override fun close() = input.close()
    }

    private fun cipher(mode: Int, key: SecretKeySpec, prefix: ByteArray, index: Int, last: Boolean): Cipher {
        val nonce =
            ByteBuffer
                .allocate(NONCE_BYTES)
                .put(prefix)
                .putInt(index)
                .put(if (last) 1 else 0)
                .array()
        return Cipher.getInstance("AES/GCM/NoPadding").apply { init(mode, key, GCMParameterSpec(TAG_BYTES * 8, nonce)) }
    }

    private fun fileKey(ownerKey: ByteArray, fileSalt: ByteArray, header: ByteArray): SecretKeySpec {
        val prk = hmac(fileSalt, ownerKey)
        val okm = hmac(prk, INFO + header + byteArrayOf(1))
        return SecretKeySpec(okm.copyOf(KEY_BYTES), "AES")
    }

    /** HKDF of the user key with a label of its own, apart from the file key. */
    private fun check(ownerKey: ByteArray, fileSalt: ByteArray): ByteArray =
        hmac(hmac(fileSalt, ownerKey), CHECK_INFO + byteArrayOf(1)).copyOf(CHECK_BYTES)

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            doFinal(data)
        }

    private val MAGIC = "LVBACKUP".toByteArray()
    private val INFO = "lightview-backup v1".toByteArray()
    private val CHECK_INFO = "lightview-backup v1 check".toByteArray()
    private const val VERSION: Byte = 1

    const val SEGMENT = 1 shl 20
    private const val FILE_SALT_BYTES = 32
    private const val PREFIX_BYTES = 7
    private const val NONCE_BYTES = 12
    private const val TAG_BYTES = 16
    private const val CHECK_BYTES = 16
    private val HEADER_BYTES = 8 + 2 + SALT_BYTES + FILE_SALT_BYTES + PREFIX_BYTES
}

private const val SALT_BYTES = 16
private const val KEY_BYTES = 32

private fun random(n: Int) = ByteArray(n).also { SecureRandom().nextBytes(it) }
