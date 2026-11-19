// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.backup.BackupLevel
import `in`.onpy.lightview.engine.io.DocumentVersion
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.time.Instant
import java.time.format.DateTimeParseException

/** Who this device is, as its entry tells the library's other devices. */
data class DeviceInfo(val name: String, val model: String, val appVersion: String)

/** The copy's choices cover every batch before [opsNext]. */
data class CopySummary(val seq: Long, val at: Instant, val level: BackupLevel, val bytes: Long, val opsNext: Long)

data class Condemned(val pack: String, val since: Instant)

/**
 * A device's entry, `dev/<stream>`: sealed like every file
 * but the keyring, and rewritten in place by its device only.
 *
 * [seq] rises with every write, and the writer counts it up on the phone before uploading;
 * [opsNext] is its next batch of choices; [copies] the dated copies it keeps; [condemned]
 * its packs no copy needs, which it deletes after a wait; [keyring] the highest keyring
 * version its build reads (1 for builds before key rotation, 3 from key epochs), which holds
 * the library's move to key epochs back until every device in use reads them; [head] the
 * key epoch it last took (§10.9); [marks] whether its build reads marks of deletion
 * ([Deletion.READS]; 0 when its entry doesn't say), which holds a deletion of Drive's data
 * back while a device in use doesn't. Readers keep each device's highest [seq], [opsNext], newest
 * copy and head: any of them going backwards is a rollback ([wentBack],
 * [SyncStore.sawEntry]).
 */
data class DeviceEntry(
    val stream: String,
    val info: DeviceInfo,
    val lastSeen: Instant,
    val seq: Long,
    val opsNext: Long,
    val copies: List<CopySummary> = emptyList(),
    val condemned: List<Condemned> = emptyList(),
    val keyring: Int = Keyring.READS,
    val head: String? = null,
    val marks: Int = Deletion.READS,
) {
    val newestCopy: Long get() = copies.maxOfOrNull { it.seq } ?: -1

    /**
     * An entry naming no copy is not a rollback: a removed device (its copies deleted) writes its
     * entry again so, and it names no older copy to restore from.
     */
    fun wentBack(top: Top): Boolean =
        seq < top.seq || opsNext < top.opsNext || (copies.isNotEmpty() && newestCopy < top.newestCopy)

    /** The highest values seen of a device's entry, so far. */
    data class Top(val seq: Long, val opsNext: Long, val newestCopy: Long) {
        fun max(entry: DeviceEntry) =
            Top(maxOf(seq, entry.seq), maxOf(opsNext, entry.opsNext), maxOf(newestCopy, entry.newestCopy))
    }

    fun encode(): ByteArray = toJson().toString().toByteArray()

    private fun toJson(): JSONObject =
        JSONObject()
            .put("format", FORMAT)
            .put("version", VERSION)
            .put("readVersion", READ_VERSION)
            .put("stream", stream)
            .put("name", info.name)
            .put("model", info.model)
            .put("appVersion", info.appVersion)
            .put("lastSeen", lastSeen.toString())
            .put("seq", seq)
            .put("opsNext", opsNext)
            .put("keyring", keyring)
            .apply { head?.let { put("head", it) } }
            .put("marks", marks)
            .put(
                "copies",
                JSONArray(
                    copies.map {
                        JSONObject()
                            .put("seq", it.seq)
                            .put("at", it.at.toString())
                            .put("level", it.level.wire)
                            .put("bytes", it.bytes)
                            .put("opsNext", it.opsNext)
                    },
                ),
            ).put(
                "condemned",
                JSONArray(condemned.map { JSONObject().put("pack", it.pack).put("since", it.since.toString()) }),
            )

    /** What [decode] made of an entry. */
    sealed interface Decoded {
        data class Valid(val entry: DeviceEntry) : Decoded

        /** This app can't tell what it says, and never writes over it. */
        data object Newer : Decoded

        data object Damaged : Decoded
    }

    companion object {
        const val FORMAT = "lightview-device"

        /**
         * Versions 1 and 2 were plain entries of builds before the pipeline (§10.4); 4 adds
         * `keyring`, 5 `head`, 6 `marks`, which version 3 readers ignore.
         */
        const val VERSION = 6
        const val READ_VERSION = 3

        /**
         * Refused unless it names the device its logical name does, so an entry copied under
         * another device's name is no entry.
         */
        fun decode(logical: Logical, plain: ByteArray): Decoded =
            try {
                val root = JSONObject(String(plain))
                when {
                    root.optString("format") != FORMAT -> {
                        Decoded.Damaged
                    }

                    DocumentVersion.of(root, VERSION, oldest = READ_VERSION) == DocumentVersion.Newer -> {
                        Decoded.Newer
                    }

                    DocumentVersion.of(root, VERSION, oldest = READ_VERSION) == DocumentVersion.Older -> {
                        Decoded.Damaged
                    }

                    root.getString("stream") != logical.stream || logical.kind != FileKind.Device -> {
                        Decoded.Damaged
                    }

                    else -> {
                        Decoded.Valid(fromJson(root))
                    }
                }
            } catch (_: JSONException) {
                Decoded.Damaged
            } catch (_: DateTimeParseException) {
                Decoded.Damaged
            }

        private fun fromJson(root: JSONObject): DeviceEntry {
            val copies = root.optJSONArray("copies") ?: JSONArray()
            val condemned = root.optJSONArray("condemned") ?: JSONArray()
            return DeviceEntry(
                stream = root.getString("stream"),
                info = DeviceInfo(root.getString("name"), root.optString("model"), root.optString("appVersion")),
                lastSeen = Instant.parse(root.getString("lastSeen")),
                seq = root.getLong("seq"),
                opsNext = root.getLong("opsNext"),
                copies =
                    (0 until copies.length()).mapNotNull { i ->
                        val c = copies.getJSONObject(i)
                        // A level this app doesn't know is a copy it can't restore at its level; left out.
                        BackupLevel.parse(c.getString("level"))?.let { level ->
                            CopySummary(
                                c.getLong("seq"),
                                Instant.parse(c.getString("at")),
                                level,
                                c.getLong("bytes"),
                                c.getLong("opsNext"),
                            )
                        }
                    },
                condemned =
                    (0 until condemned.length()).map { i ->
                        val c = condemned.getJSONObject(i)
                        Condemned(c.getString("pack"), Instant.parse(c.getString("since")))
                    },
                keyring = root.optInt("keyring", 1),
                head = root.optString("head").ifEmpty { null },
                marks = root.optInt("marks", 0),
            )
        }

        fun ofKept(json: String): DeviceEntry? =
            try {
                fromJson(JSONObject(json))
            } catch (_: JSONException) {
                null
            } catch (_: DateTimeParseException) {
                null
            }
    }
}
