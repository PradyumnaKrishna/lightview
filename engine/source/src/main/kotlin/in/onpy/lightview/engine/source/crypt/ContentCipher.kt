// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source.crypt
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
     * A read fetches every block it covers in one read of [file] (one request over Drive).
     *
     * @throws SourceException [SourceError.Corrupt] when the size is not rclone crypt's; a block that fails its
     *   check throws the same from [SourceFile.read].
     */
    fun open(file: SourceFile): SourceFile =
        Plain(file, plainSize(file.size) ?: throw SourceException(SourceError.Corrupt, "Not an rclone crypt file"))

    private inner class Plain(private val cipher: SourceFile, override val size: Long) : SourceFile by cipher {
        private var nonce: ByteArray? = null
        private var cachedIndex = -1L
        private var cached = ByteArray(0)

        // Positional reads may come from several threads; the cached block is shared.
        @Synchronized
        override fun read(position: Long, dst: ByteBuffer): Int {
            if (position >= size) return -1
            val first = position / BLOCK
            if (first == cachedIndex) return copy(cached, position - first * BLOCK, dst)
            val end = minOf(size, position + minOf(dst.remaining().toLong(), MAX_SPAN))
            val last = (end - 1) / BLOCK
            val blocks = readSpan(first, last)
            var copied = 0
            blocks.forEachIndexed { i, block ->
                copied +=
                    copy(
                        block,
                        if (i ==
                            0
                        ) {
                            position - first * BLOCK
                        } else {
                            0
                        },
                        dst,
                    )
            }
            cached = blocks.last()
            cachedIndex = last
            return copied
        }

        private fun copy(block: ByteArray, from: Long, dst: ByteBuffer): Int {
            val count = minOf(dst.remaining(), block.size - from.toInt())
            dst.put(block, from.toInt(), count)
            return count
        }

        private fun readSpan(first: Long, last: Long): List<ByteArray> {
            val withHeader = nonce == null && first == 0L
            if (nonce == null && !withHeader) nonce = header(readFully(0, HEADER))
            val start = HEADER + first * BLOCK_CIPHER
            val end = minOf(cipher.size, HEADER + (last + 1) * BLOCK_CIPHER)
            val bytes = readFully(if (withHeader) 0 else start, (end - if (withHeader) 0 else start).toInt())
            if (withHeader) nonce = header(bytes)
            val boxes = if (withHeader) HEADER else 0
            return (first..last).map { index ->
                val from = boxes + ((index - first) * BLOCK_CIPHER).toInt()
                open(bytes.copyOfRange(from, minOf(bytes.size, from + BLOCK_CIPHER)), blockNonce(index))
            }
        }

        private fun readFully(position: Long, length: Int): ByteArray {
            val buffer = ByteBuffer.allocate(length)
            while (buffer.hasRemaining() && cipher.read(position + buffer.position(), buffer) > 0) Unit
            if (buffer.hasRemaining()) throw SourceException(SourceError.Changed, "The file ended early")
            return buffer.array()
        }

        private fun header(bytes: ByteArray): ByteArray {
            if (bytes.size < HEADER || !bytes.copyOf(MAGIC.size).contentEquals(MAGIC)) {
                throw SourceException(SourceError.Corrupt, "Not an rclone crypt file")
            }
            return bytes.copyOfRange(MAGIC.size, HEADER)
        }

        private fun blockNonce(index: Long): ByteArray {
            val out = nonce!!.copyOf()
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

    internal companion object {
        private val MAGIC = "RCLONE\u0000\u0000".toByteArray()
        private const val HEADER = 32
        private const val TAG = 16
        const val BLOCK = 65536
        private const val BLOCK_CIPHER = BLOCK + TAG

        /** Caps one read's plaintext, so a large read holds little memory. */
        private const val MAX_SPAN = 64L * BLOCK
    }
}
