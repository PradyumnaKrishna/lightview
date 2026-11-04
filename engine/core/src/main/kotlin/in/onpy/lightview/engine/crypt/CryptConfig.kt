// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.crypt

import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

enum class NameMode { Standard, Obfuscate, Off }

enum class NameEncoding { Base32, Base64 }

/**
 * One rclone crypt remote's settings, as an `rclone.conf` section holds them. Light View
 * imports only this section: the Drive token comes from its own sign-in.
 *
 * @property salt empty when the remote has no `password2`; [CryptKeys] then uses rclone's default.
 */
data class CryptConfig(
    val password: String,
    val salt: String,
    val names: NameMode,
    val directoryNames: Boolean,
    val encoding: NameEncoding,
    val suffix: String,
) {
    sealed interface Parsed {
        /** [section] is the remote's own section of the config, the only part worth keeping. */
        data class Valid(val config: CryptConfig, val section: String) : Parsed

        /** Not a crypt section Light View can read; [reason] says why, for the user. */
        data class Invalid(val reason: String) : Parsed
    }

    companion object {
        /** Reads the only crypt section when [remote] is null. */
        fun parse(text: String, remote: String? = null): Parsed {
            val sections = sections(text).filterValues { it["type"] == "crypt" }
            val name =
                when {
                    remote != null -> {
                        remote.takeIf { it in sections }
                            ?: return Parsed.Invalid("No crypt remote named \"$remote\".")
                    }

                    sections.size == 1 -> {
                        sections.keys.single()
                    }

                    sections.isEmpty() -> {
                        return Parsed.Invalid("No crypt remote in this config.")
                    }

                    else -> {
                        return Parsed.Invalid("Several crypt remotes: choose one.")
                    }
                }
            val section = sections.getValue(name)
            val password = section["password"]?.let(::reveal) ?: return Parsed.Invalid("The remote has no password.")
            val names =
                when (section["filename_encryption"] ?: "standard") {
                    "standard" -> NameMode.Standard
                    "obfuscate" -> NameMode.Obfuscate
                    "off" -> NameMode.Off
                    else -> return Parsed.Invalid("Unknown filename_encryption.")
                }
            val encoding =
                when (section["filename_encoding"] ?: "base32") {
                    "base32" -> NameEncoding.Base32

                    "base64" -> NameEncoding.Base64

                    else -> return Parsed.Invalid(
                        "Light View reads base32 and base64 names, not ${section["filename_encoding"]}.",
                    )
                }
            return Parsed.Valid(
                CryptConfig(
                    password = password,
                    salt = section["password2"]?.let(::reveal).orEmpty(),
                    names = names,
                    directoryNames = section["directory_name_encryption"] != "false",
                    encoding = encoding,
                    // rclone: "none" means no suffix, and a suffix gains a leading dot.
                    suffix =
                        section["suffix"].let {
                            if (it ==
                                null
                            ) {
                                ".bin"
                            } else if (it == "none") {
                                ""
                            } else {
                                "." + it.removePrefix(".")
                            }
                        },
                ),
                section = "[$name]\n" + section.entries.joinToString("") { (key, value) -> "$key = $value\n" },
            )
        }

        private fun sections(text: String): Map<String, Map<String, String>> {
            val sections = mutableMapOf<String, MutableMap<String, String>>()
            var current: MutableMap<String, String>? = null
            for (line in text.lineSequence().map { it.trim() }) {
                when {
                    line.startsWith("[") && line.endsWith("]") -> {
                        current = mutableMapOf<String, String>().also { sections[line.trim('[', ']')] = it }
                    }

                    '=' in line -> {
                        current?.put(line.substringBefore('=').trim(), line.substringAfter('=').trim())
                    }
                }
            }
            return sections
        }

        /**
         * Undoes rclone's `obscure`: a 16-byte IV, then AES-256-CTR under a key fixed in rclone. It is not
         * encryption; the Keystore protects the config on the phone.
         */
        private fun reveal(obscured: String): String {
            val bytes = Base64.getUrlDecoder().decode(obscured.trimEnd('='))
            val cipher = Cipher.getInstance("AES/CTR/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(OBSCURE_KEY, "AES"), IvParameterSpec(bytes, 0, 16))
            return String(cipher.doFinal(bytes, 16, bytes.size - 16))
        }

        private val OBSCURE_KEY =
            byteArrayOf(
                0x9c.toByte(),
                0x93.toByte(),
                0x5b,
                0x48,
                0x73,
                0x0a,
                0x55,
                0x4d,
                0x6b,
                0xfd.toByte(),
                0x7c,
                0x63,
                0xc8.toByte(),
                0x86.toByte(),
                0xa9.toByte(),
                0x2b,
                0xd3.toByte(),
                0x90.toByte(),
                0x19,
                0x8e.toByte(),
                0xb8.toByte(),
                0x12,
                0x8a.toByte(),
                0xfb.toByte(),
                0xf4.toByte(),
                0xde.toByte(),
                0x16,
                0x2b,
                0x8b.toByte(),
                0x95.toByte(),
                0xf6.toByte(),
                0x38,
            )
    }
}
