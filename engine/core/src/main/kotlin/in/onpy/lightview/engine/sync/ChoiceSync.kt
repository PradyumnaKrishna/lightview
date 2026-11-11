// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.io.DocumentVersion
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.user.ChoiceLogFile
import `in`.onpy.lightview.engine.user.UserData
import org.json.JSONException
import org.json.JSONObject
import java.time.Clock
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.UUID

/**
 * Keeps the user's choices the same on every device of the library, through Drive's app
 * data.
 *
 * Each device writes only its own files: batches of its operations (`ops/<stream>/<seq>`)
 * and, once they pile up, a snapshot of the whole state (`snap/<stream>/<gen>`), after
 * which it deletes its own older files. It reads every other device's files and merges
 * them; merging is idempotent and the newest operation per key wins, so files read
 * twice, out of order or after a snapshot change nothing. Nothing is ever inferred from a
 * missing file.
 *
 * A run reads what changed since the last ([UserData.syncState]'s page token; a first run
 * lists everything), publishes this device's unpublished operations as one batch,
 * compacts when due, and refreshes this device's entry. Failures to reach Drive are
 * [in.onpy.lightview.engine.source.SourceException]s; what was done before one stays done.
 *
 * @param device this device's model, shown in other devices' Settings › Devices.
 */
class ChoiceSync(
    private val data: AppData,
    private val key: DataKey,
    private val user: UserData,
    private val device: String,
    private val clock: Clock,
) {
    /**
     * What a run did: operations merged from other devices and published from this one, and
     * files refused; [stopped] when it was cancelled while reading, and nothing was published.
     */
    data class Report(
        val merged: Int,
        val published: Int,
        val damaged: Int,
        val otherKey: Int,
        val stopped: Boolean = false,
    )

    /** What reading other devices' files gave. */
    private class Pulled(val merged: Int, val damaged: Int, val otherKey: Int, val stopped: Boolean)

    /**
     * @param progress files read of those to read from other devices, as each is read.
     * @param stopped asked before each file; true ends the run there. What was merged
     *   stays; the position in Drive's changes isn't moved, so the next run reads the rest
     *   (merging an operation twice changes nothing).
     */
    fun run(progress: (done: Int, total: Int) -> Unit = { _, _ -> }, stopped: () -> Boolean = { false }): Report {
        if (user.syncState().stream.isEmpty()) user.startSyncStream(UUID.randomUUID().toString())
        val stream = user.syncState().stream
        val pulled = pull(stream, progress, stopped)
        if (pulled.stopped) return Report(pulled.merged, 0, pulled.damaged, pulled.otherKey, stopped = true)
        val published = push(stream)
        compactIfDue(stream)
        heartbeat(stream)
        return Report(pulled.merged, published, pulled.damaged, pulled.otherKey)
    }

    /** Merges every file other devices wrote since the last run. */
    private fun pull(stream: String, progress: (done: Int, total: Int) -> Unit, stopped: () -> Boolean): Pulled {
        val state = user.syncState()
        val changes =
            state.page_token?.let { token -> data.changes(token) }
                // The token first: a file written while listing shows again next time, never missed.
                ?: data.startToken().let { token -> AppDataChanges(data.list(), emptyList(), token) }
        val own = ownNames(stream)
        val others = changes.changed.filter { it.name !in own }
        val toRead = others.filter { SEALED_NAME.matches(it.name) }
        // Packs are left to ContentSync, which reads them within the daily limit.
        user.pendPacks(others.filter(ContentSync::isPack).map { UserData.PendingPack(it.id, it.name, it.size) })
        user.dropPendingPacks(changes.removed)
        val next = changes.next
        var merged = 0
        var damaged = 0
        var otherKey = 0
        progress(0, toRead.size)
        for ((i, file) in toRead.withIndex()) {
            if (stopped()) return Pulled(merged, damaged, otherKey, stopped = true)
            progress(i, toRead.size)
            when (val opened = key.open(file.name, data.read(file.id))) {
                is DataKey.Opened.Open -> {
                    val batch = Batch.decode(opened.plain)
                    if (batch == null || batch.stream == stream) {
                        if (batch == null) damaged++
                        continue
                    }
                    user.mergeLog(batch.ops, synced = true)
                    merged += batch.ops.size
                }

                DataKey.Opened.OtherKey -> {
                    otherKey++
                }

                DataKey.Opened.Damaged -> {
                    damaged++
                }
            }
        }
        user.setSyncPageToken(next)
        progress(toRead.size, toRead.size)
        return Pulled(merged, damaged, otherKey, stopped = false)
    }

    private fun push(stream: String): Int {
        val pending = user.unpublished()
        if (pending.isEmpty()) return 0
        val seq = user.syncState().next_seq
        val logical = "ops/$stream/$seq"
        data.create(key.nameOf(logical), key.seal(logical, Batch(stream, pending.map { it.second }).encode()))
        user.published(seq + 1, pending.last().first)
        return pending.size
    }

    /**
     * Past [COMPACT_AFTER] batches since the last snapshot: uploads a snapshot of the whole
     * state, reads it back, and only then deletes this device's batches and snapshots it
     * replaces. Interrupted, nothing is lost: deletion comes last and repeats next run.
     */
    private fun compactIfDue(stream: String) {
        val state = user.syncState()
        if (state.next_seq - state.snapshot_seq < COMPACT_AFTER) return
        val gen = state.snapshot_gen + 1
        val logical = "snap/$stream/$gen"
        val sealed = key.seal(logical, Batch(stream, user.snapshotOps()).encode())
        val id = data.create(key.nameOf(logical), sealed)
        check(key.open(key.nameOf(logical), data.read(id)) is DataKey.Opened.Open) { "The snapshot did not read back" }
        user.snapshotted(gen, state.next_seq)
        val replaced =
            (0 until state.next_seq).map { key.nameOf("ops/$stream/$it") }.toSet() +
                (1 until gen).map { key.nameOf("snap/$stream/$it") }
        data.list().filter { it.name in replaced }.forEach { data.delete(it.id) }
    }

    /** This device's entry, so other devices list it with when it was last seen; not secret. */
    private fun heartbeat(stream: String) {
        val entry = DeviceEntry(stream, device, clock.instant()).properties()
        val file = user.syncState().device_file
        try {
            if (file != null) return data.setProperties(file, entry)
        } catch (e: SourceException) {
            // Gone (the user deleted Light View's data on Drive): written afresh below.
            if (e.error != SourceError.NotFound) throw e
        }
        user.setSyncDeviceFile(data.create("$DEVICE_PREFIX$stream.json", ByteArray(0), entry))
    }

    /**
     * The Drive names of the files this device wrote that are still there: batches since its
     * last snapshot, that snapshot, and its packs.
     */
    private fun ownNames(stream: String): Set<String> {
        val state = user.syncState()
        return (state.snapshot_seq..state.next_seq).map { key.nameOf("ops/$stream/$it") }.toSet() +
            key.nameOf("snap/$stream/${state.snapshot_gen}") +
            // Up to the pack being sent now, which another run may list before it is counted.
            (0..state.next_pack).map { ContentSync.driveName(key, ContentSync.packName(stream, it)) }
    }

    /** A batch or snapshot's content: the operations one device published. */
    private class Batch(val stream: String, val ops: List<UserData.LoggedOp>) {
        fun encode(): ByteArray =
            JSONObject()
                .put("format", FORMAT)
                .put("version", VERSION)
                .put("readVersion", VERSION)
                .put("stream", stream)
                .put("ops", ChoiceLogFile.opsToJson(ops))
                .toString()
                .toByteArray()

        companion object {
            fun decode(plain: ByteArray): Batch? =
                try {
                    val root = JSONObject(String(plain))
                    if (root.optString("format") != FORMAT ||
                        DocumentVersion.of(root, VERSION, oldest = VERSION) != DocumentVersion.Readable
                    ) {
                        null
                    } else {
                        Batch(root.getString("stream"), ChoiceLogFile.opsFromJson(root.getJSONArray("ops")).first)
                    }
                } catch (_: JSONException) {
                    null
                }
        }
    }

    /**
     * A device's entry, `device-<stream>.json`: an empty file
     * whose Drive app properties say who it is and when it last synced, so all of them list
     * in one request and a sync updates them without uploading anything. Not sealed, so a
     * device can be listed before the recovery key is entered.
     */
    data class DeviceEntry(val stream: String, val name: String, val lastSeen: Instant) {
        fun properties(): Map<String, String> =
            mapOf(
                "format" to DEVICE_FORMAT,
                "version" to "$DEVICE_VERSION",
                "readVersion" to "$DEVICE_VERSION",
                "device" to stream,
                "name" to name.utf8Prefix(PROPERTY_BYTES - "name".length),
                "lastSeen" to lastSeen.toString(),
            )

        companion object {
            /** The entry in a file's app [properties], or null when they aren't one this app reads. */
            fun of(properties: Map<String, String>): DeviceEntry? {
                if (properties["format"] != DEVICE_FORMAT) return null
                val root = JSONObject(properties)
                if (DocumentVersion.of(root, DEVICE_VERSION, oldest = DEVICE_VERSION) !=
                    DocumentVersion.Readable
                ) {
                    return null
                }
                return try {
                    DeviceEntry(
                        properties["device"] ?: return null,
                        properties["name"] ?: return null,
                        Instant.parse(properties["lastSeen"] ?: return null),
                    )
                } catch (_: DateTimeParseException) {
                    null
                }
            }

            /**
             * An entry written by early builds, in the file's content (format version 1).
             *
             * Deprecated: rewritten as properties by each device's next sync.
             */
            fun fromContent(bytes: ByteArray): DeviceEntry? =
                try {
                    val o = JSONObject(String(bytes))
                    if (o.optString("format") != DEVICE_FORMAT || o.optInt("version") != 1) {
                        null
                    } else {
                        DeviceEntry(o.getString("device"), o.getString("name"), Instant.parse(o.getString("lastSeen")))
                    }
                } catch (_: JSONException) {
                    null
                } catch (_: DateTimeParseException) {
                    null
                }
        }
    }

    companion object {
        /** Drive refuses an app property whose key and value take more than this, in UTF-8. */
        private const val PROPERTY_BYTES = 124

        /** The longest start of this string that takes at most [bytes] in UTF-8, cut between characters. */
        private fun String.utf8Prefix(bytes: Int): String {
            var used = 0
            var end = 0
            while (end < length) {
                val code = codePointAt(end)
                val size = String(Character.toChars(code)).toByteArray().size
                if (used + size > bytes) break
                used += size
                end += Character.charCount(code)
            }
            return substring(0, end)
        }

        const val FORMAT = "lightview-choice-batch"
        const val VERSION = 1
        const val DEVICE_FORMAT = "lightview-device"
        private const val DEVICE_VERSION = 2

        /** Device entries are named `device-<stream>.json`. */
        const val DEVICE_PREFIX = "device-"

        /** Batches since the last snapshot that make the next one due. */
        const val COMPACT_AFTER = 64L

        /**
         * Sealed choice files are named by a hex HMAC; packs by `pack-` and one
         * ([ContentSync.PACK_PREFIX]), the keyring and device entries by plain names.
         */
        private val SEALED_NAME = Regex("[0-9a-f]{64}")
    }
}
