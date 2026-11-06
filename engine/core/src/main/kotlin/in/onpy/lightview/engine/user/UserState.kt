// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.user

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.time.Instant

/** Everything the user chose, as an export file carries it. */
data class UserState(val marks: List<MarkEntry>, val albums: List<AlbumEntry>) {
    /** Every fingerprint the state names. */
    val fingerprints: Set<Fingerprint>
        get() =
            (
                marks.map { it.fingerprint } +
                    albums.flatMap { a -> a.items.map { it.fingerprint } + listOfNotNull(a.cover) }
            ).toSet()
}

data class MarkEntry(val fingerprint: Fingerprint, val mark: Mark, val markedAt: Long)

data class AlbumEntry(
    val id: String,
    val name: AlbumName,
    val cover: Fingerprint?,
    val createdAt: Long,
    val updatedAt: Long,
    val items: List<AlbumItemEntry>,
)

data class AlbumItemEntry(val fingerprint: Fingerprint, val addedAt: Long)

/** Which file a fingerprint was when exported; for people reading the file, never for matching. */
data class FileHint(val name: String, val folder: String, val size: Long)

/**
 * The export file: versioned JSON naming files only by [Fingerprint], with
 * [FileHint]s beside them. It lists hidden items, so the app asks for the device
 * credential before writing one.
 *
 * ```
 * {"format": "lightview-user-state", "version": 1, "exportedAt": "2026-10-27T10:00:00Z",
 *  "marks": [{"fingerprint": "…", "kind": "favorite", "markedAt": 1761559200000}],
 *  "albums": [{"id": "…", "name": "Goa", "cover": null, "createdAt": …, "updatedAt": …,
 *              "items": [{"fingerprint": "…", "addedAt": …}]}],
 *  "files": {"<fingerprint>": {"name": "IMG_1.jpg", "folder": "2025/goa", "size": 123}}}
 * ```
 */
object UserStateFile {
    const val FORMAT = "lightview-user-state"
    const val VERSION = 1

    /**
     * The format name the app's earlier versions (before the rename to Light View) wrote.
     * Its exports are the same format; only reading accepts it.
     *
     * Deprecated: reading the earlier versions' choices exports, for moving from the
     * earlier versions and pre-squash installs.
     */
    private const val PREVIOUS_APP_FORMAT = "lumavault-user-state"

    fun encode(state: UserState, files: Map<Fingerprint, FileHint>, exportedAt: Instant): String =
        JSONObject()
            .put("format", FORMAT)
            .put("version", VERSION)
            .put("exportedAt", exportedAt.toString())
            .put(
                "marks",
                JSONArray(
                    state.marks.map {
                        JSONObject()
                            .put(
                                "fingerprint",
                                it.fingerprint.hex,
                            ).put("kind", it.mark.dbValue)
                            .put("markedAt", it.markedAt)
                    },
                ),
            ).put(
                "albums",
                JSONArray(
                    state.albums.map { album ->
                        JSONObject()
                            .put("id", album.id)
                            .put("name", album.name.value)
                            .put("cover", album.cover?.hex ?: JSONObject.NULL)
                            .put("createdAt", album.createdAt)
                            .put("updatedAt", album.updatedAt)
                            .put(
                                "items",
                                JSONArray(
                                    album.items.map {
                                        JSONObject()
                                            .put(
                                                "fingerprint",
                                                it.fingerprint.hex,
                                            ).put("addedAt", it.addedAt)
                                    },
                                ),
                            )
                    },
                ),
            ).put(
                "files",
                JSONObject().also { all ->
                    files.forEach { (fingerprint, hint) ->
                        all.put(
                            fingerprint.hex,
                            JSONObject().put("name", hint.name).put("folder", hint.folder).put("size", hint.size),
                        )
                    }
                },
            ).toString(1)

    /** What [decode] made of a file. */
    sealed interface Decoded {
        /** [skipped] entries were malformed and left out; the rest is in [state]. */
        data class Valid(val state: UserState, val skipped: Int) : Decoded

        /** Not an export file this version can read. */
        data class Invalid(val reason: String) : Decoded
    }

    /** Reads an export file; malformed entries are skipped and counted, never guessed at. */
    fun decode(text: String): Decoded {
        val root =
            try {
                JSONObject(text)
            } catch (e: JSONException) {
                return Decoded.Invalid("Not JSON: ${e.message}")
            }
        if (root.optString("format") !in
            setOf(FORMAT, PREVIOUS_APP_FORMAT)
        ) {
            return Decoded.Invalid("Not a Light View export")
        }
        val version = root.optInt("version", -1)
        if (version !in 1..VERSION) return Decoded.Invalid("Export version $version is not supported")
        var skipped = 0
        val marks =
            root.optJSONArray("marks").objects().mapNotNull { m ->
                val fingerprint = Fingerprint.parse(m.optString("fingerprint"))
                val mark = Mark.entries.firstOrNull { it.dbValue == m.optString("kind") }
                if (fingerprint == null || mark == null) {
                    skipped++
                    null
                } else {
                    MarkEntry(fingerprint, mark, m.optLong("markedAt"))
                }
            }
        val albums =
            root.optJSONArray("albums").objects().mapNotNull { a ->
                val name = AlbumName.parse(a.optString("name"))
                val id = a.optString("id")
                if (name == null || id.isBlank()) {
                    skipped++
                    return@mapNotNull null
                }
                val items =
                    a.optJSONArray("items").objects().mapNotNull { item ->
                        Fingerprint
                            .parse(
                                item.optString("fingerprint"),
                            )?.let { AlbumItemEntry(it, item.optLong("addedAt")) }
                            ?: null.also { skipped++ }
                    }
                AlbumEntry(
                    id = id,
                    name = name,
                    cover = if (a.isNull("cover")) null else Fingerprint.parse(a.optString("cover")),
                    createdAt = a.optLong("createdAt"),
                    updatedAt = a.optLong("updatedAt"),
                    items = items,
                )
            }
        return Decoded.Valid(UserState(marks, albums), skipped)
    }

    private fun JSONArray?.objects(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
}
