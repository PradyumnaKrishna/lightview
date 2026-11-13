// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.io.DocumentVersion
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
 * lists everything), classifying each file by its tag ([DataKey.kindOf]): device entries
 * are kept in [store] and checked for a rollback, batches merged. It then publishes this
 * device's unpublished operations as one batch, compacts when due, and writes this
 * device's entry when due ([DeviceEntries]). Failures to reach Drive are
 * [in.onpy.lightview.engine.source.SourceException]s; what was done before one stays done.
 */
class ChoiceSync(
    private val data: AppData,
    private val key: DataKey,
    private val user: UserData,
    private val store: SyncStore,
    device: DeviceInfo,
    private val clock: Clock,
) {
    private val entries = DeviceEntries(data, key, user, store, device, clock)

    /**
     * What a run did: operations merged from other devices and published from this one, and
     * files refused; [stopped] when it was cancelled while reading, and nothing was published.
     * [rolledBack] names a device whose entry went back to an older state.
     */
    data class Report(
        val merged: Int,
        val published: Int,
        val damaged: Int,
        val otherKey: Int,
        val stopped: Boolean = false,
        val rolledBack: String? = null,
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
        val rolledBack = store.rolledBack()?.name
        if (pulled.stopped) {
            return Report(pulled.merged, 0, pulled.damaged, pulled.otherKey, stopped = true, rolledBack = rolledBack)
        }
        // A copy of this install elsewhere wrote this stream's entry past this phone's count:
        // this phone starts a stream of its own, so the two never write over each other.
        if (user.syncState().stream != stream) return run(progress, stopped)
        val published = push(stream)
        compactIfDue(stream)
        entries.write()
        return Report(pulled.merged, published, pulled.damaged, pulled.otherKey, rolledBack = rolledBack)
    }

    /** Merges every file other devices wrote since the last run, and keeps every device's entry. */
    private fun pull(stream: String, progress: (done: Int, total: Int) -> Unit, stopped: () -> Boolean): Pulled {
        val state = user.syncState()
        val changes =
            state.page_token?.let { token -> data.changes(token) }
                // The token first: a file written while listing shows again next time, never missed.
                ?: data.startToken().let { token -> AppDataChanges(data.list(), emptyList(), token) }
        val own = ownNames(stream)
        val others = changes.changed.filter { it.name !in own }
        var damaged = 0
        var otherKey = 0
        val toRead = mutableListOf<Pair<AppDataFile, FileKind?>>()
        for (file in others) {
            val kind = key.kindOf(file)
            when {
                file.name == Keyring.FILE -> {}

                file.name.startsWith(DeviceEntries.PLAIN_PREFIX) -> {
                    PlainEntry
                        .of(
                            file.properties,
                        )?.let { store.sawPlainEntry(file.id, it.stream, it.name, it.lastSeen) }
                }

                // 8 MiB packs of the layout before the pipeline: never read, each device's own data is the source.
                file.name.startsWith(LEGACY_PACK_PREFIX) -> {}

                kind == FileKind.Pack || kind == FileKind.Copy -> {
                    store.sawFile(file, kind)
                }

                kind == FileKind.Index -> {
                    store.sawFile(file, kind)
                    if (!store.knowsIndex(file.id)) toRead += file to kind
                }

                kind != null -> {
                    toRead += file to kind
                }

                // Tagged, but not by this library's key: another key's, or forged.
                file.properties.containsKey(DataKey.TAG) -> {
                    otherKey++
                }

                // An untagged batch or snapshot of a build before tags.
                SEALED_NAME.matches(file.name) -> {
                    toRead += file to null
                }
            }
        }
        store.forgetFiles(changes.removed)
        val next = changes.next
        var merged = 0
        progress(0, toRead.size)
        for ((i, pair) in toRead.withIndex()) {
            if (stopped()) return Pulled(merged, damaged, otherKey, stopped = true)
            progress(i, toRead.size)
            val (file, kind) = pair
            if (kind == FileKind.Device) {
                if (!readEntry(file, stream)) damaged++
                continue
            }
            if (kind == FileKind.Index) {
                val index =
                    key.openAs(FileKind.Index, file, data.read(file.id))?.let { (logical, plain) ->
                        PackIndex.decode(logical, plain)
                    }
                if (index == null) damaged++ else store.sawIndex(file.id, index)
                continue
            }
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

    /**
     * Reads a device's entry into [store]; false when it couldn't be read. This device's
     * own entry ahead of its count means another install writes the same stream (this one
     * was copied): this one then starts a new stream.
     */
    private fun readEntry(file: AppDataFile, stream: String): Boolean {
        val entry =
            key.openAs(FileKind.Device, file, data.read(file.id))?.let { (logical, plain) ->
                (DeviceEntry.decode(logical, plain) as? DeviceEntry.Decoded.Valid)?.entry
            }
        if (entry == null) {
            store.unreadable(file.id, FileKind.Device)
            return false
        }
        store.read(file.id)
        if (entry.stream == stream && entry.seq > store.ownEntry().seq) {
            user.startSyncStream(UUID.randomUUID().toString())
            return true
        }
        store.sawEntry(file.id, entry)
        return true
    }

    private fun push(stream: String): Int {
        val pending = user.unpublished()
        if (pending.isEmpty()) return 0
        val seq = user.syncState().next_seq
        data.createSealed(key, Logical.ops(stream, seq), Batch(stream, pending.map { it.second }).encode())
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
        val id = data.create(key.nameOf(logical), sealed, key.propertiesOf(FileKind.Ops, key.nameOf(logical)))
        check(key.open(key.nameOf(logical), data.read(id)) is DataKey.Opened.Open) { "The snapshot did not read back" }
        user.snapshotted(gen, state.next_seq)
        val replaced =
            (0 until state.next_seq).map { key.nameOf("ops/$stream/$it") }.toSet() +
                (1 until gen).map { key.nameOf("snap/$stream/$it") }
        data.list().filter { it.name in replaced }.forEach { data.delete(it.id) }
    }

    /**
     * The Drive names of the choice files this device wrote that are still there: batches
     * since its last snapshot, and that snapshot.
     */
    private fun ownNames(stream: String): Set<String> {
        val state = user.syncState()
        return (state.snapshot_seq..state.next_seq).map { key.nameOf("ops/$stream/$it") }.toSet() +
            key.nameOf("snap/$stream/${state.snapshot_gen}")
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
     * A plain entry of a build before this layout, `device-<stream>.json` (format version 2):
     * an empty file whose app properties say who it is and when it last synced. Read only to
     * know such a device is still in use, as it holds back the new layout.
     *
     * Deprecated: goes once every device writes sealed entries.
     */
    data class PlainEntry(val stream: String, val name: String, val lastSeen: Instant) {
        companion object {
            /** The entry in a file's app [properties], or null when they aren't one. */
            fun of(properties: Map<String, String>): PlainEntry? {
                if (properties["format"] != DeviceEntry.FORMAT) return null
                return try {
                    PlainEntry(
                        properties["device"] ?: return null,
                        properties["name"] ?: return null,
                        Instant.parse(properties["lastSeen"] ?: return null),
                    )
                } catch (_: DateTimeParseException) {
                    null
                }
            }
        }
    }

    companion object {
        const val FORMAT = "lightview-choice-batch"
        const val VERSION = 1

        /** Batches since the last snapshot that make the next one due. */
        const val COMPACT_AFTER = 64L

        /** 8 MiB packs of builds before the pipeline are named `pack-` and a hex HMAC. */
        const val LEGACY_PACK_PREFIX = "pack-"

        /** Untagged batches of builds before tags are named by a bare hex HMAC. */
        private val SEALED_NAME = Regex("[0-9a-f]{64}")
    }
}
