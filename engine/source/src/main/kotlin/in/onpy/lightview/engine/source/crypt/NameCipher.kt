// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source.crypt
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

class NameCipher(private val keys: CryptKeys, private val config: CryptConfig) {
    private val encrypt = aes(Cipher.ENCRYPT_MODE)
    private val decrypt = aes(Cipher.DECRYPT_MODE)

    /** Null when it is not a name of this remote (a stray file). */
    fun decryptName(name: String): String? =
        when (config.names) {
            NameMode.Off -> {
                name
                    .takeIf {
                        it.length > config.suffix.length && it.endsWith(config.suffix)
                    }?.removeSuffix(config.suffix)
            }

            NameMode.Obfuscate -> {
                deobfuscate(name)
            }

            NameMode.Standard -> {
                decryptStandard(name)
            }
        }

    fun decryptFolder(name: String): String? =
        if (config.names == NameMode.Off || !config.directoryNames) name else decryptName(name)

    private fun decryptStandard(name: String): String? {
        val bytes = decode(name) ?: return null
        if (bytes.isEmpty() || bytes.size % 16 != 0) return null
        val padded = eme(bytes)
        val pad = padded.last().toInt() and 0xFF
        if (pad !in 1..16 ||
            (padded.size - pad until padded.size).any { padded[it].toInt() and 0xFF != pad }
        ) {
            return null
        }
        return String(padded, 0, padded.size - pad, Charsets.UTF_8)
    }

    private fun decode(name: String): ByteArray? =
        when (config.encoding) {
            NameEncoding.Base32 -> {
                base32hex(name)
            }

            NameEncoding.Base64 -> {
                try {
                    Base64.getUrlDecoder().decode(name)
                } catch (_: IllegalArgumentException) {
                    null
                }
            }
        }

    private fun base32hex(text: String): ByteArray? {
        // Lengths that leave a partial byte are not base32, as Go's decoder agrees.
        if (text.length % 8 in setOf(1, 3, 6)) return null
        val out = java.io.ByteArrayOutputStream()
        var buffer = 0L
        var bits = 0
        for (c in text) {
            val value = BASE32HEX.indexOf(c.uppercaseChar()).takeIf { it >= 0 } ?: return null
            buffer = (buffer shl 5) or value.toLong()
            bits += 5
            if (bits >= 8) {
                bits -= 8
                out.write((buffer shr bits).toInt() and 0xFF)
            }
        }
        return out.toByteArray()
    }

    /** EME (ECB-mix-ECB) decryption over AES-256 with the name key and tweak, as rclone uses it via rfjakob/eme. */
    private fun eme(input: ByteArray): ByteArray {
        val m = input.size / 16
        val l = Array(m) { ByteArray(16) }
        var li = encrypt.doFinal(ByteArray(16))
        for (j in 0 until m) {
            li = double(li)
            l[j] = li
        }
        val c = Array(m) { j -> decrypt.doFinal(xor(input.copyOfRange(j * 16, j * 16 + 16), l[j])) }
        var mp = xor(c[0], keys.nameTweak)
        for (j in 1 until m) mp = xor(mp, c[j])
        val mc = decrypt.doFinal(mp)
        var mask = xor(mp, mc)
        for (j in 1 until m) {
            mask = double(mask)
            c[j] = xor(c[j], mask)
        }
        var first = xor(mc, keys.nameTweak)
        for (j in 1 until m) first = xor(first, c[j])
        c[0] = first
        val out = ByteArray(input.size)
        for (j in 0 until m) xor(decrypt.doFinal(c[j]), l[j]).copyInto(out, j * 16)
        return out
    }

    /** Multiplication by 2 in GF(2^128), in the byte order rfjakob/eme uses. */
    private fun double(block: ByteArray): ByteArray {
        val out = ByteArray(16)
        out[0] = ((block[0].toInt() shl 1) xor (if (block[15] < 0) 135 else 0)).toByte()
        for (j in 1 until 16) out[j] = ((block[j].toInt() shl 1) or (if (block[j - 1] < 0) 1 else 0)).toByte()
        return out
    }

    private fun xor(a: ByteArray, b: ByteArray) = ByteArray(16) { (a[it].toInt() xor b[it].toInt()).toByte() }

    private fun aes(mode: Int) =
        Cipher.getInstance("AES/ECB/NoPadding").apply {
            init(mode, SecretKeySpec(keys.nameKey, "AES"))
        }

    /**
     * Reverses rclone's obfuscation: "<shift>.<rotated name>". Each character is rotated
     * back within its class (digits, letters, Latin-1, wider runes) by an amount derived
     * from the shift and the name key; "!" quotes the next character.
     */
    private fun deobfuscate(name: String): String? {
        val dot = name.indexOf('.')
        if (dot <= 0) return null
        val shift = name.substring(0, dot)
        val text = name.substring(dot + 1)
        if (shift == "!") return text
        var dir = shift.toIntOrNull() ?: return null
        for (b in keys.nameKey) dir += b.toInt() and 0xFF
        val out = StringBuilder()
        var quoted = false
        var i = 0
        while (i < text.length) {
            val r = text.codePointAt(i)
            i += Character.charCount(r)
            val plain =
                when {
                    r == '!'.code && !quoted -> {
                        quoted = true
                        continue
                    }

                    quoted -> {
                        r
                    }

                    r in '0'.code..'9'.code -> {
                        rotate(r, '0'.code, 10, dir % 9 + 1)
                    }

                    r in 'A'.code..'Z'.code || r in 'a'.code..'z'.code -> {
                        rotateLetter(r, dir % 25 + 1)
                    }

                    r in 0xA0..0xFF -> {
                        rotate(r, 0xA0, 96, dir % 95 + 1)
                    }

                    r >= 0x100 -> {
                        rotate(r, r - r % 256, 256, dir % 127 + 1)
                    }

                    else -> {
                        r
                    }
                }
            quoted = false
            out.appendCodePoint(plain)
        }
        return out.toString()
    }

    /** Letters rotate through one cycle of 52, A–Z then a–z. */
    private fun rotateLetter(r: Int, by: Int): Int {
        val index = if (r <= 'Z'.code) r - 'A'.code else r - 'a'.code + 26
        val back = (index - by + 52) % 52
        return if (back < 26) 'A'.code + back else 'a'.code + back - 26
    }

    private fun rotate(r: Int, base: Int, span: Int, by: Int): Int {
        val back = r - by
        return if (back < base) back + span else back
    }

    private companion object {
        const val BASE32HEX = "0123456789ABCDEFGHIJKLMNOPQRSTUV"
    }
}
