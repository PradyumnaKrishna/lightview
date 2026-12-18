// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source.crypt
import org.bouncycastle.crypto.generators.SCrypt

/** Deriving takes a noticeable moment (scrypt), so derive once per remote. */
class CryptKeys private constructor(val dataKey: ByteArray, val nameKey: ByteArray, val nameTweak: ByteArray) {
    companion object {
        fun derive(config: CryptConfig): CryptKeys {
            val salt = if (config.salt.isEmpty()) DEFAULT_SALT else config.salt.toByteArray()
            val key = SCrypt.generate(config.password.toByteArray(), salt, 16384, 8, 1, 80)
            return CryptKeys(key.copyOfRange(0, 32), key.copyOfRange(32, 64), key.copyOfRange(64, 80))
        }

        private val DEFAULT_SALT =
            byteArrayOf(
                0xA8.toByte(),
                0x0D,
                0xF4.toByte(),
                0x3A,
                0x8F.toByte(),
                0xBD.toByte(),
                0x03,
                0x08,
                0xA7.toByte(),
                0xCA.toByte(),
                0xB8.toByte(),
                0x3E,
                0x58,
                0x1F,
                0x86.toByte(),
                0xB1.toByte(),
            )
    }
}
