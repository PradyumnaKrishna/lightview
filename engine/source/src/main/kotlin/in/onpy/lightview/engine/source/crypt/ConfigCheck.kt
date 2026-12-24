// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source.crypt
import `in`.onpy.lightview.engine.common.hmac
import `in`.onpy.lightview.engine.source.Listing
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import java.nio.ByteBuffer
import java.security.MessageDigest

sealed interface ConfigCheck {
    data object Opens : ConfigCheck

    data object DoesNotOpen : ConfigCheck

    data class CantCheck(val error: SourceError) : ConfigCheck

    companion object {
        private const val MAX_FOLDERS = 20

        /**
         * Reads a block of the first non-empty file in [encrypted] (the ciphertext): names alone can't tell, as
         * obfuscated and plain names decode under any password.
         */
        fun of(config: CryptConfig, encrypted: MediaSource, keys: CryptKeys = CryptKeys.derive(config)): ConfigCheck {
            val plain = CryptSource(encrypted, config, keys)
            val pending = ArrayDeque(listOf(plain.root))
            var looked = 0
            while (pending.isNotEmpty() && looked++ < MAX_FOLDERS) {
                val dir = pending.removeFirst()
                when (val listing = plain.list(dir)) {
                    is Listing.Failed -> {
                        // No name decodes with these keys.
                        return if (listing.error == SourceError.KeyMismatch) DoesNotOpen else CantCheck(listing.error)
                    }

                    is Listing.Listed -> {
                        // An empty file has no block to authenticate: it opens under any password.
                        listing.files.firstOrNull { it.size > 0 }?.let { return read(plain, it.locator) }
                        pending += listing.dirs
                    }
                }
            }
            // No file found: an empty remote opens; one holding anything whose names don't decrypt does not.
            return when (val raw = encrypted.list(encrypted.root)) {
                is Listing.Failed -> CantCheck(raw.error)
                is Listing.Listed -> if (raw.files.isEmpty() && raw.dirs.isEmpty()) Opens else DoesNotOpen
            }
        }

        /**
         * Synced with the folder, so a device tells whether its config opens it without reading anything. Not a
         * secret: testing passwords against it costs rclone's scrypt per guess, as the folder's own files do.
         */
        fun value(config: CryptConfig, keys: CryptKeys, folderId: String): String {
            val key = keys.dataKey + keys.nameKey + keys.nameTweak
            val input =
                listOf(
                    "lightview-crypt-check",
                    folderId,
                    config.names.name,
                    config.encoding.name,
                    config.directoryNames.toString(),
                    config.suffix,
                ).joinToString("\u0000")
            return hmac(key, input.toByteArray()).copyOf(CHECK_BYTES).toHexString()
        }

        fun fits(config: CryptConfig, keys: CryptKeys, folderId: String, check: String): Boolean =
            MessageDigest.isEqual(value(config, keys, folderId).toByteArray(), check.toByteArray())

        const val CHECK_BYTES = 16

        private fun read(source: MediaSource, locator: String): ConfigCheck =
            try {
                source.open(locator).use { it.read(0, ByteBuffer.allocate(1)) }
                Opens
            } catch (e: SourceException) {
                if (e.error == SourceError.Corrupt) DoesNotOpen else CantCheck(e.error)
            }
    }
}
