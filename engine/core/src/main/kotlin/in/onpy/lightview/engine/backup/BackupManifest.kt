// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup

import `in`.onpy.lightview.engine.catalog.CatalogSchema
import `in`.onpy.lightview.engine.kept.db.KeptDatabase
import `in`.onpy.lightview.engine.user.db.UserDatabase
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.time.Instant
import java.time.format.DateTimeParseException

/** The databases a full backup carries, by file name, with the schema version this app reads. */
enum class BackupDatabase(val fileName: String, val schemaVersion: Long) {
    Catalog("catalog.db", CatalogSchema.version),
    Kept("kept.db", KeptDatabase.Schema.version),
    User("user.db", UserDatabase.Schema.version),
}

/** A library folder a backup holds: its kind and root, as the catalog names them, and its name. */
data class BackupFolder(val kind: String, val root: String, val name: String)

/**
 * What a full backup holds, written as its first entry (`manifest.json`) so a restore
 * can describe and check the file before reading the rest.
 *
 * ```
 * {"format": "lightview-backup", "version": 1, "createdAt": "2026-10-30T10:00:00Z", "app": "0.3.0",
 *  "schemas": {"catalog.db": 11, "kept.db": 3, "user.db": 1}, "includesPreviews": false,
 *  "databaseBytes": 123, "thumbnails": 15700, "thumbnailBytes": 456, "previews": 0, "previewBytes": 0,
 *  "folders": [{"kind": "drive-crypt", "root": "<Drive ID>", "name": "Library"}]}
 * ```
 *
 * @property schemas each database's `user_version` as snapshotted.
 * @property databaseBytes the three snapshots together, uncompressed.
 * @property folders the library folders it holds; null in backups made before they were named.
 * @property fromPreviousApp made by the app's earlier versions, whose folders were the phone's.
 *   Deprecated: goes with [PREVIOUS_APP_FORMAT].
 */
data class BackupManifest(
    val createdAt: Instant,
    val appVersion: String,
    val schemas: Map<BackupDatabase, Long>,
    val includesPreviews: Boolean,
    val databaseBytes: Long,
    val thumbnails: Int,
    val thumbnailBytes: Long,
    val previews: Int,
    val previewBytes: Long,
    val folders: List<BackupFolder>? = null,
    val fromPreviousApp: Boolean = false,
) {
    /** Everything the backup holds, uncompressed. */
    val bytes: Long get() = databaseBytes + thumbnailBytes + previewBytes

    fun encode(): String =
        JSONObject()
            .put("format", FORMAT)
            .put("version", VERSION)
            .put("createdAt", createdAt.toString())
            .put("app", appVersion)
            .put("schemas", JSONObject().also { all -> schemas.forEach { (db, v) -> all.put(db.fileName, v) } })
            .put("includesPreviews", includesPreviews)
            .put("databaseBytes", databaseBytes)
            .put("thumbnails", thumbnails)
            .put("thumbnailBytes", thumbnailBytes)
            .put("previews", previews)
            .put("previewBytes", previewBytes)
            .apply {
                folders?.let { all ->
                    put(
                        "folders",
                        JSONArray(
                            all.map { JSONObject().put("kind", it.kind).put("root", it.root).put("name", it.name) },
                        ),
                    )
                }
            }.toString(1)

    /** What [decode] made of a manifest. */
    sealed interface Decoded {
        data class Valid(val manifest: BackupManifest) : Decoded

        /** Not a backup this app can restore; [reason] says why, for the user. */
        data class Invalid(val reason: String) : Decoded
    }

    companion object {
        const val FORMAT = "lightview-backup"
        const val VERSION = 1

        /**
         * The format name the app's earlier versions (before the rename to Light View)
         * wrote. Its backups are the same format, so the user's library moves across
         * with zero downloads; only reading accepts it.
         *
         * Deprecated: reading the earlier versions' backups, for moving from the
         * earlier versions and pre-squash installs.
         */
        private const val PREVIOUS_APP_FORMAT = "lumavault-backup"

        /**
         * Reads a manifest and checks that this app can restore the backup: a known
         * format version, and no database newer than this app's schema (a newer app
         * made it; restoring would fail to open).
         */
        fun decode(text: String): Decoded {
            try {
                val root = JSONObject(text)
                if (root.optString("format") !in setOf(FORMAT, PREVIOUS_APP_FORMAT)) {
                    return Decoded.Invalid("Not a Light View backup")
                }
                val version = root.optInt("version", -1)
                if (version !in 1..VERSION) return Decoded.Invalid("Backup version $version is not supported")
                val schemaObject = root.getJSONObject("schemas")
                val schemas = BackupDatabase.entries.associateWith { schemaObject.getLong(it.fileName) }
                if (schemas.any { (db, v) -> v > db.schemaVersion }) {
                    return Decoded.Invalid("Made by a newer version of Light View; update the app first")
                }
                return Decoded.Valid(
                    BackupManifest(
                        createdAt = Instant.parse(root.getString("createdAt")),
                        appVersion = root.optString("app"),
                        schemas = schemas,
                        includesPreviews = root.getBoolean("includesPreviews"),
                        databaseBytes = root.getLong("databaseBytes"),
                        thumbnails = root.getInt("thumbnails"),
                        thumbnailBytes = root.getLong("thumbnailBytes"),
                        previews = root.getInt("previews"),
                        previewBytes = root.getLong("previewBytes"),
                        folders =
                            root.optJSONArray("folders")?.let { all ->
                                (0 until all.length()).map {
                                    val f = all.getJSONObject(it)
                                    BackupFolder(f.getString("kind"), f.getString("root"), f.optString("name"))
                                }
                            },
                        fromPreviousApp = root.optString("format") == PREVIOUS_APP_FORMAT,
                    ),
                )
            } catch (e: JSONException) {
                return Decoded.Invalid("The backup's description is damaged: ${e.message}")
            } catch (e: DateTimeParseException) {
                return Decoded.Invalid("The backup's description is damaged: ${e.message}")
            }
        }
    }
}
