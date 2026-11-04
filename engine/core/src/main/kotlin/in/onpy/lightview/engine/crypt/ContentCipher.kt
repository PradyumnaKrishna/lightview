// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.crypt

import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.SourceFile
import org.bouncycastle.crypto.engines.XSalsa20Engine
import org.bouncycastle.crypto.macs.Poly1305
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.ParametersWithIV
import java.nio.ByteBuffer

/**
 * rclone crypt's file contents: a 32-byte header ("RCLONE\0\0" and a 24-byte nonce), then 64 KiB blocks, each a
 * NaCl secretbox (a 16-byte Poly1305 tag, then XSalsa20 ciphertext) under the nonce plus the block's index.
 */
class ContentCipher(private val keys: CryptKeys) {
    /** Null when no valid file has [cipherSize] bytes. */
    fun plainSize(cipherSize: Long): Long? {
        val body = cipherSize - HEADER
        if (body < 0) return null
        val residue = body % BLOCK_CIPHER
        if (residue in 1..TAG) return null
        return body / BLOCK_CIPHER * BLOCK + if (residue == 0L) 0 else residue - TAG
    }

    /**
     * The plaintext of [file] for positional reads.
     *
     * @throws SourceException [SourceError.Corrupt] when the header or size is not rclone
     *   crypt's; a block that fails its check throws the same from [SourceFile.read].
     */
    fun open(file: SourceFile): SourceFile {
        val size = plainSize(file.size) ?: throw SourceException(SourceError.Corrupt, "Not an rclone crypt file")
        val header = ByteBuffer.allocate(HEADER)
        while (header.hasRemaining() && file.read(header.position().toLong(), header) > 0) Unit
        if (header.hasRemaining() || !header.array().copyOf(MAGIC.size).contentEquals(MAGIC)) {
            throw SourceException(SourceError.Corrupt, "Not an rclone crypt file")
        }
        return Plain(file, size, header.array().copyOfRange(MAGIC.size, HEADER))
    }

    private inner class Plain(private val cipher: SourceFile, override val size: Long, private val nonce: ByteArray) :
        SourceFile by cipher {
        private var cachedIndex = -1L
        private var cached = ByteArray(0)

        // Positional reads may come from several threads; the cached block is shared.
        @Synchronized
        override fun read(position: Long, dst: ByteBuffer): Int {
            if (position >= size) return -1
            val index = position / BLOCK
            val block = block(index)
            val offset = (position - index * BLOCK).toInt()
            val count = minOf(dst.remaining(), block.size - offset)
            dst.put(block, offset, count)
            return count
        }

        /** Block [index], decrypted and checked; the last one is kept, as reads come in small steps. */
        private fun block(index: Long): ByteArray {
            if (index == cachedIndex) return cached
            val start = HEADER + index * BLOCK_CIPHER
            val box = ByteBuffer.allocate(minOf(BLOCK_CIPHER.toLong(), cipher.size - start).toInt())
            while (box.hasRemaining() && cipher.read(start + box.position(), box) > 0) Unit
            if (box.hasRemaining()) throw SourceException(SourceError.Changed, "The file ended early")
            cached = open(box.array(), blockNonce(index))
            cachedIndex = index
            return cached
        }

        private fun blockNonce(index: Long): ByteArray {
            val out = nonce.copyOf()
            var carry = index
            var i = 0
            // rclone adds the block index to the nonce as a little-endian number.
            while (carry != 0L && i < out.size) {
                val sum = (out[i].toLong() and 0xFF) + (carry and 0xFF)
                out[i] = sum.toByte()
                carry = (carry ushr 8) + (sum ushr 8)
                i++
            }
            return out
        }
    }

    /** NaCl `secretbox_open`: XSalsa20 gives the Poly1305 key, then the plaintext; the tag must match. */
    private fun open(box: ByteArray, nonce: ByteArray): ByteArray {
        val stream = XSalsa20Engine().apply { init(false, ParametersWithIV(KeyParameter(keys.dataKey), nonce)) }
        val macKey = ByteArray(32)
        stream.processBytes(ByteArray(32), 0, 32, macKey, 0)
        val tag = ByteArray(TAG)
        Poly1305().apply {
            init(KeyParameter(macKey))
            update(box, TAG, box.size - TAG)
            doFinal(tag, 0)
        }
        if (!java.security.MessageDigest.isEqual(tag, box.copyOf(TAG))) {
            throw SourceException(SourceError.Corrupt, "A block failed its check")
        }
        return ByteArray(box.size - TAG).also { stream.processBytes(box, TAG, it.size, it, 0) }
    }

    private companion object {
        val MAGIC = "RCLONE\u0000\u0000".toByteArray()
        const val HEADER = 32
        const val TAG = 16
        const val BLOCK = 65536
        const val BLOCK_CIPHER = BLOCK + TAG
    }
}
