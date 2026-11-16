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
 * Each device writes only its own files: batches of its operations (`ops/<stream>/<seq>`),
 * deleted once one of its dated copies covers them ([CopySync]). It reads every other
 * device's batches and merges them, and a device's newest copy when batches it covers
 * were missed (gone before this device read them); merging is idempotent and the newest
 * operation per key wins, so files read twice or out of order change nothing. Nothing is
 * ever inferred from a missing file.
 *
 * A run reads what changed since the last ([UserData.syncState]'s page token; a first run
 * lists everything), classifying each file by its tag ([DataKey.kindOf]): member cards are
 * read first, device entries are kept in [store] and checked for a rollback, indexes kept,
 * batches merged. Once the library signs, a file whose writer is no member waits, and one
 * not signed by its writer is refused ([DataKey.read]). It then
 * publishes this device's unpublished operations as one batch, and writes this device's
 * entry when due ([DeviceEntries]). Failures to reach Drive are
 * [in.onpy.lightview.engine.source.SourceException]s; what was done before one stays done.
 */
class ChoiceSync(
    private val data: AppData,
    private val key: DataKey,
    private val user: UserData,
    private val store: SyncStore,
    device: DeviceInfo,
    private val clock: Clock,
    /**
     * This device's keys once the library signs (a keyring of version 2): what it writes is
     * signed, and what others wrote is checked against the members ([Roster]). Null before.
     */
    private val signer: DeviceKeys? = null,
) {
    private val entries = DeviceEntries(data, key, user, store, device, clock, signer)

    /**
     * What a run did: operations merged from other devices and published from this one, and
     * files refused; [stopped] when it was cancelled while reading, and nothing was published.
     * [rolledBack] names a device whose entry went back to an older state; [newerApp] when a
     * device's entry was written by a newer app than this one, which can't read it.
     */
    data class Report(
        val merged: Int,
        val published: Int,
        val damaged: Int,
        val otherKey: Int,
        val stopped: Boolean = false,
        val rolledBack: String? = null,
        val newerApp: Boolean = false,
    )

    /** A newer app's entry was met in this run. */
    private var newerApp = false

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
        newerApp = false
        // Choices held back as dated ahead whose time came, from earlier runs.
        user.releaseHeld()
        val pulled = pull(stream, progress, stopped)
        val rolledBack = store.rolledBack()?.name
        if (pulled.stopped) {
            return Report(pulled.merged, 0, pulled.damaged, pulled.otherKey, stopped = true, rolledBack = rolledBack)
        }
        // A copy of this install elsewhere wrote this stream's entry past this phone's count:
        // this phone starts a stream of its own, so the two never write over each other.
        if (user.syncState().stream != stream) return run(progress, stopped)
        val published = push(stream)
        entries.write()
        return Report(
            pulled.merged,
            published,
            pulled.damaged,
            pulled.otherKey,
            rolledBack = rolledBack,
            newerApp = newerApp,
        )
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
        val tally = Tally()
        val cards = mutableListOf<AppDataFile>()
        val toRead = mutableListOf<Pair<AppDataFile, FileKind?>>()
        val plain = mutableListOf<Pair<AppDataFile, PlainEntry>>()
        for (file in others) {
            val kind = key.kindOf(file)
            when {
                file.name == Keyring.FILE -> {}

                // Taken once this run's batches are merged ([SyncStore.sawPlainEntry]).
                file.name.startsWith(DeviceEntries.PLAIN_PREFIX) -> {
                    PlainEntry.of(file.properties)?.let { plain += file to it }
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

                // Read before the rest, which are checked against the members they name.
                kind == FileKind.Card -> {
                    cards += file
                }

                kind != null -> {
                    toRead += file to kind
                }

                // Tagged, but not by this library's key: another key's, or forged.
                file.properties.containsKey(DataKey.TAG) -> {
                    tally.otherKey++
                }

                // An untagged batch or snapshot of a build before tags.
                SEALED_NAME.matches(file.name) -> {
                    toRead += file to null
                }
            }
        }
        store.forgetFiles(changes.removed)
        val next = changes.next
        readCards(cards, tally)
        progress(0, toRead.size)
        for ((i, pair) in toRead.withIndex()) {
            if (stopped()) return Pulled(tally.merged, tally.damaged, tally.otherKey, stopped = true)
            progress(i, toRead.size)
            readFile(pair.first, pair.second, stream, tally)
        }
        // Files that waited for a card or a generation of the key this run brought: read again.
        if (signer != null) {
            for (id in store.waiting(stamp())) {
                if (stopped()) return Pulled(tally.merged, tally.damaged, tally.otherKey, stopped = true)
                val file = data.file(id)
                if (file == null) {
                    store.doneWaiting(id)
                    continue
                }
                val kind = key.kindOf(file)
                if (kind == FileKind.Card) readCards(listOf(file), tally) else readFile(file, kind, stream, tally)
            }
        }
        plain.forEach { (file, entry) ->
            store.sawPlainEntry(file.id, entry.stream, entry.name, entry.lastSeen, clock.instant())
        }
        val fromCopies =
            mergeMissed(stream) ?: return Pulled(tally.merged, tally.damaged + 1, tally.otherKey, stopped = false)
        user.setSyncPageToken(next)
        progress(toRead.size, toRead.size)
        return Pulled(tally.merged + fromCopies, tally.damaged, tally.otherKey, stopped = false)
    }

    /** What reading files came to so far in a run. */
    private class Tally(var merged: Int = 0, var damaged: Int = 0, var otherKey: Int = 0)

    /** The members now, once the library signs; null before (a keyring of version 1). */
    private fun roster(): Roster? = signer?.let { store.roster(key.gen) }

    /** What a file waits under: the generation held and the members at it ([SyncStore.waiting]). */
    private fun stamp(): String = "${key.gen}|${store.roster(key.gen).stamp}"

    /**
     * Reads one file of another device's, of [kind] (null for an untagged batch of a build
     * before tags): an entry kept, an index kept, a batch merged. One that waits ([Read.Waiting],
     * [Read.OtherKey]) is kept for later ([SyncStore.wait]).
     */
    private fun readFile(file: AppDataFile, kind: FileKind?, stream: String, tally: Tally) {
        store.doneWaiting(file.id)
        val roster = roster()
        if (kind == FileKind.Device) {
            if (!readEntry(file, stream, roster)) tally.damaged++
            return
        }
        val bytes = data.read(file.id, kind?.most ?: FileKind.LEGACY_MOST)
        if (bytes == null) {
            tally.damaged++
            return
        }
        if (kind == FileKind.Index) {
            when (val read = key.read(FileKind.Index, file, bytes, roster)) {
                is Read.Open -> {
                    PackIndex.decode(read.logical, read.plain)?.let { store.sawIndex(file.id, it) }
                        ?: tally.damaged++
                }

                Read.Waiting -> {
                    store.wait(file.id, stamp())
                }

                Read.OtherKey -> {
                    tally.otherKey++.also { store.wait(file.id, stamp()) }
                }

                Read.Damaged -> {
                    tally.damaged++
                }
            }
            return
        }
        val batch =
            if (roster == null) {
                // Before the library signs: batches and snapshots of builds before alike.
                when (val opened = key.open(file.name, bytes, kind?.most ?: FileKind.LEGACY_MOST)) {
                    is DataKey.Opened.Open -> Logical.parse(opened.logical) to opened.plain
                    DataKey.Opened.OtherKey -> null.also { tally.otherKey++ }
                    DataKey.Opened.Damaged -> null.also { tally.damaged++ }
                }
            } else {
                when (val read = key.read(FileKind.Ops, file, bytes, roster)) {
                    is Read.Open -> {
                        read.logical to read.plain
                    }

                    Read.Waiting -> {
                        null.also { store.wait(file.id, stamp()) }
                    }

                    Read.OtherKey -> {
                        null.also {
                            tally.otherKey++
                            store.wait(file.id, stamp())
                        }
                    }

                    Read.Damaged -> {
                        null.also { tally.damaged++ }
                    }
                }
            } ?: return
        val (logical, plain) = batch
        val decoded = Batch.decode(plain)
        if (decoded == null) {
            tally.damaged++
            return
        }
        if (decoded.stream == stream) return
        user.mergeLog(decoded.ops, synced = true)
        tally.merged += decoded.ops.size
        logical?.takeIf { it.kind == FileKind.Ops }?.let { store.batchMerged(it.stream, it.n) }
    }

    /**
     * Reads member cards ([Card]) into the store: each must open under the generation it
     * names and be signed by its own device, or by a member whose own card at that
     * generation is (the device that rotated the key carries the others over), so
     * self-signed ones go first. One sealed under a generation not held waits: during a
     * rotation the cards go up before the keyring, so it is no damage.
     */
    private fun readCards(files: List<AppDataFile>, tally: Tally) {
        val opened = mutableListOf<Triple<AppDataFile, ByteArray, Card>>()
        for (file in files) {
            store.doneWaiting(file.id)
            val bytes = data.read(file.id, FileKind.Card.most)
            val open = bytes?.let { key.open(file.name, it, FileKind.Card.most) }
            when {
                open is DataKey.Opened.Open -> {
                    val card =
                        Logical
                            .parse(open.logical)
                            ?.takeIf { it.kind == FileKind.Card }
                            ?.let { Card.decode(it, open.plain) }
                            ?.takeIf { it.gen == open.gen }
                    if (card == null) tally.damaged++ else opened += Triple(file, bytes, card)
                }

                open == DataKey.Opened.OtherKey -> {
                    store.wait(file.id, stamp())
                }

                else -> {
                    tally.damaged++
                }
            }
        }
        for ((file, bytes, card) in opened.sortedBy { it.third.by != it.third.stream }) {
            val signKey =
                if (card.by == card.stream) {
                    card.signKey
                } else {
                    store
                        .roster(card.gen)
                        .members
                        .firstOrNull { it.stream == card.by && it.by == it.stream }
                        ?.signKey
                }
            when {
                signKey == null -> store.wait(file.id, stamp())
                DeviceKeys.verifyFile(signKey, file, bytes) -> store.sawCard(card)
                else -> tally.damaged++
            }
        }
    }

    /**
     * Merges the choices of each other device's newest copy whose batches this device missed
     * (deleted once the copy covered them, before this device read them). Returns the
     * operations merged; null when a copy needed couldn't be read, and the position in
     * Drive's changes then stays, so the next run tries again. A device with no card yet
     * (once the library signs) is passed over: its files wait for it.
     */
    private fun mergeMissed(stream: String): Int? {
        var merged = 0
        val roster = roster()
        for (peer in store.peers()) {
            val newest = peer.entry?.copies?.maxByOrNull { it.seq } ?: continue
            if (peer.stream == stream || newest.opsNext <= store.mergedThrough(peer.stream)) continue
            if (roster != null && roster.signKeyOf(peer.stream) == null) continue
            val logical = Logical.copy(peer.stream, newest.seq)
            val fileId = store.fileNamed(key.nameOf(logical.name)) ?: return null
            val copy =
                try {
                    data.file(fileId)?.let { file ->
                        data.read(fileId, FileKind.Copy.most)?.let { bytes ->
                            (key.read(FileKind.Copy, file, bytes, roster) as? Read.Open)?.let {
                                CopyFile.decode(it.logical, it.plain)
                            }
                        }
                    }
                } catch (e: SourceException) {
                    if (e.error != SourceError.NotFound) throw e
                    null
                } ?: return null
            user.mergeLog(copy.choices, synced = true)
            store.sawCopy(logical.name, copy.items)
            store.mergedUpTo(peer.stream, copy.opsNext)
            merged += copy.choices.size
        }
        return merged
    }

    /**
     * Reads a device's entry into [store] as [roster] allows; false when it is damaged. One
     * that waits is read again later; while it is sealed under a generation not held, it is
     * unreadable, so nothing is expired meanwhile. This device's own entry ahead of its count means another install
     * writes the same stream (this one was copied): this one then starts a new stream.
     */
    private fun readEntry(file: AppDataFile, stream: String, roster: Roster?): Boolean {
        val read = data.read(file.id, FileKind.Device.most)?.let { key.read(FileKind.Device, file, it, roster) }
        if (read == Read.Waiting || read == Read.OtherKey) {
            // Under a generation not held yet, or a device known here whose card isn't read
            // yet: it may be a member's, so nothing expires meanwhile. One of a writer never
            // known here (a removed device writing again, a planted file) holds nothing back.
            if (read == Read.OtherKey || store.peers().any { it.fileId == file.id }) {
                store.unreadable(file.id, FileKind.Device)
            }
            store.wait(file.id, stamp())
            return true
        }
        val decoded = (read as? Read.Open)?.let { DeviceEntry.decode(it.logical, it.plain) }
        val entry = (decoded as? DeviceEntry.Decoded.Valid)?.entry
        if (entry == null) {
            store.unreadable(file.id, FileKind.Device)
            // A newer app's entry is no damage: this app needs updating to read it.
            if (decoded == DeviceEntry.Decoded.Newer) newerApp = true
            return decoded == DeviceEntry.Decoded.Newer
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
        data.createSealed(key, Logical.ops(stream, seq), Batch(stream, pending.map { it.second }).encode(), signer)
        user.published(seq + 1, pending.last().first)
        return pending.size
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
                .put("readVersion", READ_VERSION)
                .put("stream", stream)
                .put("ops", ChoiceLogFile.opsToJson(ops))
                .toString()
                .toByteArray()

        companion object {
            fun decode(plain: ByteArray): Batch? =
                try {
                    val root = JSONObject(String(plain))
                    if (root.optString("format") != FORMAT ||
                        DocumentVersion.of(root, VERSION, oldest = READ_VERSION) != DocumentVersion.Readable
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

        /** 2 carries the library's folders' fields, 3 `movedTo`; older readers keep them unfolded. */
        const val VERSION = 3
        const val READ_VERSION = 1

        /** 8 MiB packs of builds before the pipeline are named `pack-` and a hex HMAC. */
        const val LEGACY_PACK_PREFIX = "pack-"

        /** Untagged batches of builds before tags are named by a bare hex HMAC. */
        private val SEALED_NAME = Regex("[0-9a-f]{64}")
    }
}
