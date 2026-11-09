// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.UUID

/** How much a backup holds; each level holds the one before it. */
enum class BackupLevel(val wire: String) {
    Data("data"),

    /** Carries thumbnails only when they can't be rebuilt from the kept header blocks. */
    Details("details"),

    Complete("complete"),
    ;

    companion object {
        fun parse(wire: String): BackupLevel? = entries.firstOrNull { it.wire == wire }
    }
}

data class BackupFolder(val source: String, val crypt: Boolean, val id: String, val name: String)

data class BackupCounts(val ops: Int, val contents: Int, val thumbnails: Int, val previews: Int)

/** The backup's first entry, so a restore can describe and check the file from its first bytes. */
data class BackupManifest(
    val id: String,
    val createdAt: Instant,
    val appVersion: String,
    val device: String,
    val level: BackupLevel,
    val folders: List<BackupFolder>,
    val counts: BackupCounts,
    val bytes: Long,
) {
    fun encode(): String =
        JSONObject()
            .put("format", FORMAT)
            .put("version", VERSION)
            .put("readVersion", READ_VERSION)
            .put("id", id)
            .put("createdAt", createdAt.toString())
            .put("writer", JSONObject().put("app", "Light View").put("version", appVersion).put("device", device))
            .put("level", level.wire)
            .put(
                "folders",
                JSONArray(
                    folders.map {
                        JSONObject()
                            .put("source", it.source)
                            .put("crypt", it.crypt)
                            .put("id", it.id)
                            .put("name", it.name)
                    },
                ),
            ).put(
                "counts",
                JSONObject()
                    .put("ops", counts.ops)
                    .put("contents", counts.contents)
                    .put("thumbnails", counts.thumbnails)
                    .put("previews", counts.previews),
            ).put("bytes", bytes)
            .toString(1)

    /** What [decode] made of a manifest. */
    sealed interface Decoded {
        data class Valid(val manifest: BackupManifest) : Decoded

        /** Not a backup this app can restore; [reason] says why, for the user. */
        data class Invalid(val reason: String) : Decoded
    }

    companion object {
        const val FORMAT = "lightview-backup"

        /** The format version this app writes. */
        const val VERSION = 2

        /** The lowest format version a reader needs for what this app writes. */
        const val READ_VERSION = 2

        /** The oldest format version this app reads; format 1 is not read. */
        private const val OLDEST_READ = 2

        /** A new backup's manifest, with a fresh ID. */
        fun new(
            createdAt: Instant,
            appVersion: String,
            device: String,
            level: BackupLevel,
            folders: List<BackupFolder>,
            counts: BackupCounts,
            bytes: Long,
        ) = BackupManifest(UUID.randomUUID().toString(), createdAt, appVersion, device, level, folders, counts, bytes)

        /**
         * Reads a manifest and checks, by its versions, that this
         * app can restore the backup. Fields this app doesn't know are ignored.
         */
        fun decode(text: String): Decoded {
            try {
                val root = JSONObject(text)
                if (root.optString("format") != FORMAT) return Decoded.Invalid("Not a Light View backup")
                checkVersions(root, "backup")?.let { return Decoded.Invalid(it) }
                val level =
                    BackupLevel.parse(root.getString("level"))
                        ?: return Decoded.Invalid("The backup's description is damaged: unknown level")
                val writer = root.optJSONObject("writer") ?: JSONObject()
                val counts = root.optJSONObject("counts") ?: JSONObject()
                val folders = root.optJSONArray("folders") ?: JSONArray()
                return Decoded.Valid(
                    BackupManifest(
                        id = root.getString("id"),
                        createdAt = Instant.parse(root.getString("createdAt")),
                        appVersion = writer.optString("version"),
                        device = writer.optString("device"),
                        level = level,
                        folders =
                            (0 until folders.length()).map {
                                val f = folders.getJSONObject(it)
                                BackupFolder(
                                    source = f.getString("source"),
                                    crypt = f.optBoolean("crypt"),
                                    id = f.getString("id"),
                                    name = f.optString("name"),
                                )
                            },
                        counts =
                            BackupCounts(
                                ops = counts.optInt("ops"),
                                contents = counts.optInt("contents"),
                                thumbnails = counts.optInt("thumbnails"),
                                previews = counts.optInt("previews"),
                            ),
                        bytes = root.optLong("bytes"),
                    ),
                )
            } catch (e: JSONException) {
                return Decoded.Invalid("The backup's description is damaged: ${e.message}")
            } catch (e: DateTimeParseException) {
                return Decoded.Invalid("The backup's description is damaged: ${e.message}")
            }
        }

        /**
         * The reason this app can't read a document whose `version` and `readVersion` are
         * in [root], or null when it can: this app implements
         * versions [oldest] to [current] of it. [what] names it for the user.
         */
        internal fun checkVersions(
            root: JSONObject,
            what: String,
            current: Int = VERSION,
            oldest: Int = OLDEST_READ,
        ): String? {
            val version = root.optInt("version", -1)
            // A file without readVersion predates format 2, so it needs format 1.
            val readVersion = root.optInt("readVersion", version)
            return when {
                readVersion > current -> "Made by a newer version of Light View; update the app first"
                version < oldest -> "This $what was made by Light View 0.4 or earlier, which this version doesn't read"
                else -> null
            }
        }
    }
}
