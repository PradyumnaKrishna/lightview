// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.crypt

import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

enum class NameMode { Standard, Obfuscate, Off }

enum class NameEncoding { Base32, Base64 }

/**
 * Where a crypt remote's encrypted folder is in Drive: [path] below folder
 * [rootFolderId], which is, as rclone has it, the Drive remote's `root_folder_id`, else
 * its `team_drive`, else `root` (My Drive). [path] is as rclone writes it: a `/` inside a
 * name is `／`.
 */
data class DriveLocation(val rootFolderId: String, val path: String)

/**
 * Only the crypt section and where its Drive remote starts are imported: the Drive token comes from its own sign-in.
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
    /** Null when the remote is not on a Drive remote this config describes. */
    val location: DriveLocation?,
) {
    sealed interface Parsed {
        /** [section] keeps the Drive remote's folder settings, never its token or client. */
        data class Valid(val config: CryptConfig, val section: String) : Parsed

        /** Not a crypt section Light View can read; [reason] says why, for the user. */
        data class Invalid(val reason: String) : Parsed
    }

    companion object {
        /** Reads the only crypt section when [remote] is null. */
        fun parse(text: String, remote: String? = null): Parsed {
            if (text.lineSequence().any { it.startsWith("RCLONE_ENCRYPT_V0:") }) {
                return Parsed.Invalid("This config is encrypted: export a plain copy with `rclone config show`.")
            }
            val all = sections(text)
            val sections = all.filterValues { it["type"] == "crypt" }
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
            // Only "drive:path" on a Drive remote in this file has a location: guessing My Drive
            // could open a same-named folder elsewhere.
            val remotePath = section["remote"].orEmpty()
            val driveName = remotePath.substringBefore(':')
            val keptDrive =
                all[driveName]
                    ?.takeIf { ':' in remotePath && it["type"] == "drive" }
                    ?.filter { (key, value) -> (key == "root_folder_id" || key == "team_drive") && value.isNotEmpty() }
            val location =
                keptDrive?.let {
                    DriveLocation(
                        it["root_folder_id"] ?: it["team_drive"] ?: "root",
                        remotePath.substringAfter(':').trim('/'),
                    )
                }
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
                    location = location,
                ),
                section =
                    "[$name]\n" + section.entries.joinToString("") { (key, value) -> "$key = $value\n" } +
                        keptDrive
                            ?.let { kept ->
                                "\n[$driveName]\ntype = drive\n" +
                                    kept.entries.joinToString("") { "${it.key} = ${it.value}\n" }
                            }.orEmpty(),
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
