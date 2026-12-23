// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source.crypt
import `in`.onpy.lightview.engine.source.WrappedRemote
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

enum class NameMode { Standard, Obfuscate, Off }

enum class NameEncoding { Base32, Base64 }

/**
 * Only the crypt section and where the remote it wraps starts are imported: that remote's token comes from its own sign-in.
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
    /** Null when the remote is not on a remote this config describes. */
    val wraps: WrappedRemote?,
) {
    sealed interface Parsed {
        /** [section] keeps the wrapped remote's folder settings, never its token or client. */
        data class Valid(val config: CryptConfig, val section: String) : Parsed

        data class Invalid(val problem: CryptProblem) : Parsed
    }

    companion object {
        /** Reads the only crypt section when [remote] is null. */
        fun parse(text: String, remote: String? = null): Parsed {
            if (text.lineSequence().any { it.startsWith("RCLONE_ENCRYPT_V0:") }) {
                return Parsed.Invalid(CryptProblem.EncryptedConfig)
            }
            val all = sections(text)
            val sections = all.filterValues { it["type"] == "crypt" }
            val name =
                when {
                    remote != null -> {
                        remote.takeIf { it in sections }
                            ?: return Parsed.Invalid(CryptProblem.NoSuchRemote(remote))
                    }

                    sections.size == 1 -> {
                        sections.keys.single()
                    }

                    sections.isEmpty() -> {
                        return Parsed.Invalid(CryptProblem.NoCryptRemote)
                    }

                    else -> {
                        return Parsed.Invalid(CryptProblem.SeveralRemotes)
                    }
                }
            val section = sections.getValue(name)
            // Only "name:path" on a remote in this file is described: guessing where another starts
            // could open a same-named folder elsewhere. A crypt remote inside it isn't followed.
            val remotePath = section["remote"].orEmpty()
            val wrappedName = remotePath.substringBefore(':')
            val wraps =
                all[wrappedName]
                    ?.takeIf { ':' in remotePath && it["type"] != "crypt" }
                    ?.let { wrapped ->
                        WrappedRemote(
                            wrapped["type"].orEmpty(),
                            remotePath.substringAfter(':'),
                            wrapped.filter { (key, value) -> key in KEPT && value.isNotEmpty() },
                        )
                    }
            val password = section["password"]?.let(::reveal) ?: return Parsed.Invalid(CryptProblem.NoPassword)
            val salt =
                section["password2"]?.let { reveal(it) ?: return Parsed.Invalid(CryptProblem.NoPassword) }.orEmpty()
            val names =
                when (section["filename_encryption"] ?: "standard") {
                    "standard" -> NameMode.Standard
                    "obfuscate" -> NameMode.Obfuscate
                    "off" -> NameMode.Off
                    else -> return Parsed.Invalid(CryptProblem.UnknownNameMode)
                }
            val encoding =
                when (section["filename_encoding"] ?: "base32") {
                    "base32" -> NameEncoding.Base32

                    "base64" -> NameEncoding.Base64

                    else -> return Parsed.Invalid(
                        CryptProblem.UnsupportedEncoding(section.getValue("filename_encoding")),
                    )
                }
            return Parsed.Valid(
                CryptConfig(
                    password = password,
                    salt = salt,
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
                    wraps = wraps,
                ),
                section =
                    "[$name]\n" + section.entries.joinToString("") { (key, value) -> "$key = $value\n" } +
                        wraps
                            ?.let { wrapped ->
                                "\n[$wrappedName]\ntype = ${wrapped.type}\n" +
                                    wrapped.settings.entries.joinToString("") { "${it.key} = ${it.value}\n" }
                            }.orEmpty(),
            )
        }

        /** Where a wrapped remote starts, as rclone's backends name it. */
        private val KEPT = setOf("root_folder_id", "team_drive")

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
        private fun reveal(obscured: String): String? {
            val bytes =
                try {
                    Base64.getUrlDecoder().decode(obscured.trimEnd('='))
                } catch (_: IllegalArgumentException) {
                    return null
                }
            if (bytes.size < OBSCURE_IV_BYTES) return null
            val cipher = Cipher.getInstance("AES/CTR/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(OBSCURE_KEY, "AES"),
                IvParameterSpec(bytes, 0, OBSCURE_IV_BYTES),
            )
            return String(cipher.doFinal(bytes, OBSCURE_IV_BYTES, bytes.size - OBSCURE_IV_BYTES))
        }

        private const val OBSCURE_IV_BYTES = 16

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
