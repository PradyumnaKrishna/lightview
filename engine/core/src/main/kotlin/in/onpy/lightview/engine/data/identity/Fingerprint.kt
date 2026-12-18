// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.data.identity
import `in`.onpy.lightview.engine.common.toHex
import `in`.onpy.lightview.engine.source.CRYPT_BLOCK_SIZE
import java.nio.ByteBuffer
import java.security.MessageDigest

/**
 * SHA-256 of a file's size (8 bytes, big-endian) and its first plaintext block, which every header
 * read fetches. Kept with the tag dump, so it survives rebuilds, moves and renames with no download.
 */
@JvmInline
value class Fingerprint(val hex: String) {
    init {
        require(isValid(hex)) { "Not a fingerprint: $hex" }
    }

    override fun toString() = hex

    companion object {
        fun of(size: Long, firstBlock: ByteArray): Fingerprint {
            require(firstBlock.size.toLong() == minOf(size, CRYPT_BLOCK_SIZE.toLong())) {
                "First block of ${firstBlock.size} bytes for a file of $size"
            }
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(ByteBuffer.allocate(Long.SIZE_BYTES).putLong(size).array())
            digest.update(firstBlock)
            return Fingerprint(digest.digest().toHex())
        }

        fun parse(hex: String): Fingerprint? = if (isValid(hex)) Fingerprint(hex) else null

        fun isValid(hex: String) = hex.length == 64 && hex.all { it in '0'..'9' || it in 'a'..'f' }
    }
}
