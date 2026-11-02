// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source

/**
 * Checks an `rclone.conf` the user imports, where it enters the engine.
 *
 * Usable remotes are `crypt` remotes over either
 * - Google Drive with `scope = drive.readonly`, so the credentials themselves cannot
 *   write (rclone's default scope, and any other, can); or
 * - WebDAV, which the mock cloud serves.
 *
 * Password-protected configs are refused: the bridge holds the config in memory, and
 * the Keystore-encrypted copy replaces rclone's own encryption.
 */
object RcloneConfigCheck {
    sealed interface Result {
        /** [remotes]: the usable crypt remotes, by name. */
        data class Valid(val remotes: List<String>) : Result

        data class Invalid(val reason: String) : Result
    }

    fun check(text: String): Result {
        if (text.lineSequence().any { it.startsWith("RCLONE_ENCRYPT_V") }) {
            return Result.Invalid(
                "This config is password-protected. Export an unencrypted copy (rclone config show) to import it.",
            )
        }
        val sections = parse(text)
        val crypts = sections.filterValues { it["type"] == "crypt" }
        if (crypts.isEmpty()) return Result.Invalid("No crypt remote in this config.")
        val reasons = mutableListOf<String>()
        val usable =
            crypts.keys.filter { name ->
                val base = crypts.getValue(name)["remote"]?.substringBefore(':').orEmpty()
                val backend = sections[base]
                val reason =
                    when {
                        backend == null -> {
                            "its remote \"$base\" is not in the config"
                        }

                        backend["type"] == "webdav" -> {
                            null
                        }

                        backend["type"] != "drive" -> {
                            "it is over ${backend["type"]}, not Google Drive"
                        }

                        backend["scope"] != "drive.readonly" -> {
                            "its Drive remote \"$base\" can write (scope ${backend["scope"] ?: "drive"}); use scope = drive.readonly"
                        }

                        else -> {
                            null
                        }
                    }
                reason?.let { reasons += "$name: $it" }
                reason == null
            }
        return if (usable.isEmpty()) {
            Result.Invalid(
                "No usable remote. ${reasons.joinToString("; ")}.",
            )
        } else {
            Result.Valid(usable)
        }
    }

    /**
     * The Drive remotes in [text] without a Google client of their own, a `client_id`
     * and its `client_secret`: with no ID they use rclone's shared client, whose quota
     * every rclone user shares, so Google throttles it hard (a minute's wait at a time)
     * and rclone is retiring it during 2026; with an ID but no secret, Google refuses
     * to refresh the sign-in.
     */
    fun remotesWithoutOwnClient(text: String): List<String> =
        drives(text)
            .filter { (_, keys) ->
                keys["client_id"].isNullOrBlank() || keys["client_secret"].isNullOrBlank()
            }.keys
            .toList()

    /**
     * Each Drive remote's Google client in a line, for the user to confirm what was
     * imported without revealing it: the client ID's last characters, and whether a
     * secret is set, never the secret.
     */
    fun driveClients(text: String): List<String> =
        drives(text).map { (name, keys) ->
            val id = keys["client_id"].orEmpty().removeSuffix(".apps.googleusercontent.com")
            val secret = !keys["client_secret"].isNullOrBlank()
            when {
                id.isBlank() -> "$name: rclone's shared Google client"
                !secret -> "$name: your client ID …${id.takeLast(6)}, but no client secret"
                else -> "$name: your own Google client …${id.takeLast(6)}, with its secret"
            }
        }

    private fun drives(text: String) = parse(text).filterValues { it["type"] == "drive" }

    /** INI sections to their keys and values, as rclone writes them. */
    private fun parse(text: String): Map<String, Map<String, String>> {
        val sections = linkedMapOf<String, MutableMap<String, String>>()
        var current: MutableMap<String, String>? = null
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            when {
                line.isEmpty() || line.startsWith('#') || line.startsWith(';') -> {
                    Unit
                }

                line.startsWith('[') && line.endsWith(']') -> {
                    current = sections.getOrPut(line.substring(1, line.length - 1).trim()) { mutableMapOf() }
                }

                '=' in line -> {
                    current?.put(line.substringBefore('=').trim(), line.substringAfter('=').trim())
                }
            }
        }
        return sections
    }
}
