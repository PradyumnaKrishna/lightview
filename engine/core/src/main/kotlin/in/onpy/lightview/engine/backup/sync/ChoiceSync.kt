// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup.sync

import `in`.onpy.lightview.engine.backup.sync.crypto.DataKey
import `in`.onpy.lightview.engine.backup.sync.crypto.DeviceKeys
import `in`.onpy.lightview.engine.backup.sync.crypto.Epoch
import `in`.onpy.lightview.engine.backup.sync.crypto.EpochCard
import `in`.onpy.lightview.engine.backup.sync.crypto.Roster
import `in`.onpy.lightview.engine.backup.sync.format.CopyFile
import `in`.onpy.lightview.engine.backup.sync.format.DeviceEntry
import `in`.onpy.lightview.engine.backup.sync.format.DeviceInfo
import `in`.onpy.lightview.engine.backup.sync.format.FileKind
import `in`.onpy.lightview.engine.backup.sync.format.Logical
import `in`.onpy.lightview.engine.backup.sync.format.PackIndex
import `in`.onpy.lightview.engine.backup.sync.format.Read
import `in`.onpy.lightview.engine.backup.sync.format.createSealed
import `in`.onpy.lightview.engine.backup.sync.format.read
import `in`.onpy.lightview.engine.backup.sync.space.AppData
import `in`.onpy.lightview.engine.backup.sync.space.AppDataFile
import `in`.onpy.lightview.engine.backup.sync.state.SyncStore
import `in`.onpy.lightview.engine.common.DocumentVersion
import `in`.onpy.lightview.engine.common.parsedOrNull
import `in`.onpy.lightview.engine.data.choices.ChoiceLogFile
import `in`.onpy.lightview.engine.data.choices.UserData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.time.Clock

/**
 * Each device writes only its own batches, deleted once its copy covers them; others
 * merge them, and a device's newest copy when batches it covers were missed. Merging is idempotent
 * and the newest operation per key wins, so files read twice or out of order change nothing;
 * nothing is inferred from a missing file. A change to the keys the Keys stage hasn't read ends the
 * run unpublished: nothing is written under a key that may be superseded.
 */
class ChoiceSync(
    private val data: AppData,
    private val key: DataKey,
    private val user: UserData,
    private val store: SyncStore,
    device: DeviceInfo,
    clock: Clock,
    private val signer: DeviceKeys? = null,
    private val roster: Roster? = null,
    head: String? = null,
) {
    private val entries = DeviceEntries(data, key, store, device, clock, signer, head)

    data class Report(
        val merged: Int,
        val published: Int,
        val damaged: Int,
        val otherKey: Int,
        val stopped: Boolean = false,
        val rolledBack: String? = null,
        val newerApp: Boolean = false,
        val stop: SyncProblem? = null,
        val keysDue: Boolean = false,
        val read: Map<String, Int> = emptyMap(),
    )

    private var deleted: Deletion? = null

    private var newerApp = false

    /**
     * Stopped by [keepGoing], nothing is published; the position after each page taken whole stays,
     * as merging twice changes nothing.
     */
    fun run(keepGoing: () -> Boolean = { true }): Report {
        store.stop?.let { return Report(0, 0, 0, 0, stop = it) }
        val stream = store.ensureStream()
        newerApp = false
        deleted = null
        // Choices held back as dated ahead whose time came, from earlier runs.
        user.releaseHeld()
        val tally = Tally()
        val finished = pull(stream, tally, keepGoing)
        val rolledBack = store.rolledBack()?.name
        deleted?.let {
            val stop = SyncProblem.LibraryDeleted(it.device)
            store.stop = stop
            Deletion.sweep(data, key)
            return Report(tally.merged, 0, tally.damaged, tally.otherKey, stop = stop, read = tally.read)
        }
        if (!finished) {
            return Report(
                tally.merged,
                0,
                tally.damaged,
                tally.otherKey,
                stopped = true,
                rolledBack = rolledBack,
                read = tally.read,
            )
        }
        if (store.keysDue) {
            return Report(tally.merged, 0, tally.damaged, tally.otherKey, keysDue = true, read = tally.read)
        }
        // A copy of this install elsewhere wrote this stream's entry past this phone's count:
        // this phone starts a stream of its own, so the two never write over each other.
        if (store.stream() != stream) return run(keepGoing)
        val published = push(stream)
        entries.write()
        return Report(
            tally.merged,
            published,
            tally.damaged,
            tally.otherKey,
            rolledBack = rolledBack,
            newerApp = newerApp,
            read = tally.read,
        )
    }

    private fun pull(stream: String, tally: Tally, keepGoing: () -> Boolean): Boolean {
        var token =
            store.pageToken
                // The token first: a file written while listing shows in the changes after it, never missed.
                ?: data.startToken().also { start ->
                    if (!take(data.list(), emptyList(), stream, tally, keepGoing)) return false
                    // This stream was started afresh (its entry was ahead): the run starts over.
                    if (store.stream() != stream) return true
                    store.pageToken = start
                }
        do {
            val page = data.changes(token)
            if (!take(page.changed, page.removed, stream, tally, keepGoing)) return false
            if (store.stream() != stream) return true
            store.pageToken = page.next
            token = page.next
        } while (page.more && !store.keysDue)
        // The keys changed: what waited, and missed copies, are read under the members and key the Keys stage takes.
        if (store.keysDue) return true
        if (roster != null) {
            for (id in store.waiting(stamp())) {
                if (!keepGoing()) return false
                val file = data.file(id)
                val kind = file?.let(key::kindOf)
                // Gone, or a copy, which [mergeMissed] reads again as its stamp changed.
                if (file == null || kind == null || kind == FileKind.Copy) {
                    store.doneWaiting(id)
                    continue
                }
                readFile(file, kind, stream, tally)
            }
        }
        mergeMissed(stream, tally)
        return true
    }

    /**
     * Files read before are known by their Drive file, so a page taken again after a stop costs
     * little. An unread epoch or card is kept as due before the page's place is, so the change is
     * never lost.
     */
    private fun take(
        changed: List<AppDataFile>,
        removed: List<String>,
        stream: String,
        tally: Tally,
        keepGoing: () -> Boolean,
    ): Boolean {
        val own = ownNames(stream)
        changed.firstOrNull { Deletion.libraryOf(it.name) == key.libraryId }?.let {
            deleted = Deletion.read(data, it)
            return false
        }
        val epochs by lazy { store.epochs().keys }
        val cards by lazy { store.epochCards().mapTo(mutableSetOf()) { it.fileId } }
        val toRead = mutableListOf<Pair<AppDataFile, FileKind>>()
        for (file in changed) {
            if (file.name in own) continue
            val kind = key.kindOf(file)
            when {
                // An epoch or card the Keys stage hasn't read; it reads no other name.
                file.name.startsWith(Epoch.PREFIX) -> {
                    val unread =
                        (Epoch.isEpoch(file.name) && file.name.removePrefix(Epoch.PREFIX) !in epochs) ||
                            (EpochCard.epochOf(file.name) != null && file.id !in cards)
                    if (unread) store.keysDue = true
                }

                kind == FileKind.Pack || kind == FileKind.Copy -> {
                    store.sawFile(file, kind)
                }

                kind == FileKind.Index -> {
                    store.sawFile(file, kind)
                    if (!store.knowsIndex(file.id)) toRead += file to kind
                }

                // A batch merged is never read again; by its file, as two installs of one
                // stream (before one starts afresh) can each write a batch of that name.
                kind == FileKind.Ops && store.knowsFile(file.id) -> {}

                kind != null -> {
                    toRead += file to kind
                }

                // Tagged, but not by this library's key: another key's, or forged.
                file.properties.containsKey(DataKey.TAG) -> {
                    tally.otherKey++
                }
            }
        }
        store.forgetFiles(removed)
        // Entries first (a copied install starts its own stream), then the choices, then indexes.
        val ordered =
            toRead.sortedBy { (_, kind) ->
                if (kind ==
                    FileKind.Device
                ) {
                    0
                } else if (kind == FileKind.Index) {
                    2
                } else {
                    1
                }
            }
        for (some in ordered.chunked(PARALLEL)) {
            if (!keepGoing()) return false
            fetch(some).forEach { takeFile(it, stream, tally) }
        }
        return true
    }

    private class Tally(var merged: Int = 0, var damaged: Int = 0, var otherKey: Int = 0) {
        val read = mutableMapOf<String, Int>()
    }

    private class Fetched(val file: AppDataFile, val kind: FileKind, val bytes: ByteArray?, val gone: Boolean) {
        val what: String
            get() =
                when (kind) {
                    FileKind.Device -> "entry"
                    FileKind.Ops -> "batch"
                    FileKind.Index -> "index"
                    else -> kind.name.lowercase()
                }
    }

    /** Requests, not merging, are what take time. */
    private fun fetch(files: List<Pair<AppDataFile, FileKind>>): List<Fetched> =
        runBlocking(Dispatchers.IO) {
            files
                .map { (file, kind) ->
                    async {
                        // A file larger than its kind may be isn't downloaded; one that reads as nothing is gone.
                        val fits = file.size <= kind.most
                        val bytes = if (fits) data.read(file.id, kind.most) else null
                        Fetched(file, kind, bytes, gone = fits && bytes == null)
                    }
                }.awaitAll()
        }

    private fun stamp(): String = "${key.id}|${roster?.stamp}"

    private fun readFile(file: AppDataFile, kind: FileKind, stream: String, tally: Tally) =
        takeFile(fetch(listOf(file to kind)).single(), stream, tally)

    /** One gone since it was listed is forgotten, as the change saying so would. */
    private fun takeFile(fetched: Fetched, stream: String, tally: Tally) {
        val file = fetched.file
        val kind = fetched.kind
        store.doneWaiting(file.id)
        if (fetched.gone) {
            store.forgetFiles(listOf(file.id))
            return
        }
        tally.read.merge(fetched.what, 1, Int::plus)
        val bytes = fetched.bytes
        if (kind == FileKind.Device) {
            if (!readEntry(file, bytes, stream, roster)) tally.damaged++
            return
        }
        if (bytes == null) {
            tally.damaged++
            return
        }
        if (kind == FileKind.Index) {
            when (val read = key.read(FileKind.Index, file, bytes, roster)) {
                is Read.Open -> {
                    PackIndex.decode(read.logical, read.plain)?.let { store.sawIndex(file.id, it) }
                        ?: unreadable(read.plain, PackIndex.VERSION, tally)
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
        val read =
            when (val read = key.read(FileKind.Ops, file, bytes, roster)) {
                is Read.Open -> {
                    read
                }

                Read.Waiting -> {
                    store.wait(file.id, stamp())
                    return
                }

                Read.OtherKey -> {
                    tally.otherKey++
                    store.wait(file.id, stamp())
                    return
                }

                Read.Damaged -> {
                    tally.damaged++
                    return
                }
            }
        val decoded = Batch.decode(read.plain)
        if (decoded == null) {
            unreadable(read.plain, VERSION, tally)
            return
        }
        if (decoded.stream == stream) return
        user.mergeLog(decoded.ops, synced = true)
        tally.merged += decoded.ops.size
        store.batchMerged(read.logical.stream, read.logical.n)
        store.sawFile(file, FileKind.Ops)
    }

    private fun unreadable(plain: ByteArray, version: Int, tally: Tally) {
        val judged =
            parsedOrNull {
                JSONObject(String(plain)).let { root ->
                    DocumentVersion.of(root, version, oldest = version).takeIf { root.has("version") }
                }
            }
        when (judged) {
            DocumentVersion.Newer -> newerApp = true
            DocumentVersion.Older -> Unit
            else -> tally.damaged++
        }
    }

    /**
     * A copy that can't be read holds back nothing else: its device stays behind, so a later run
     * tries again. One that opened to nothing waits until the key or the members change, as copies
     * never change.
     */
    private fun mergeMissed(stream: String, tally: Tally) {
        for (peer in store.peers()) {
            val newest = peer.entry?.copies?.maxByOrNull { it.seq } ?: continue
            if (peer.stream == stream || newest.opsNext <= store.mergedThrough(peer.stream)) continue
            if (roster != null && roster.signKeyOf(peer.stream) == null) continue
            val logical = Logical.copy(peer.stream, newest.seq)
            val name = key.nameOf(logical.name)
            // Not among the files seen (listed before this device kept them): asked of Drive by name.
            val file =
                store.fileNamed(name)?.let(data::file) ?: data.list(name).firstOrNull { it.name == name } ?: continue
            if (store.waitsUnder(file.id, stamp())) continue
            val fits = file.size <= FileKind.Copy.most
            val bytes = if (fits) data.read(file.id, FileKind.Copy.most) else null
            if (fits && bytes == null) {
                store.forgetFiles(listOf(file.id))
                continue
            }
            val read = bytes?.let { key.read(FileKind.Copy, file, it, roster) }
            val copy = (read as? Read.Open)?.let { CopyFile.decode(it.logical, it.plain) }
            if (copy == null) {
                store.wait(file.id, stamp())
                when (read) {
                    Read.Waiting -> {}

                    Read.OtherKey -> {
                        tally.otherKey++
                    }

                    is Read.Open -> {
                        unreadable(read.plain, CopyFile.VERSION, tally)
                    }

                    Read.Damaged, null -> {
                        tally.damaged++
                    }
                }
                continue
            }
            store.doneWaiting(file.id)
            tally.read.merge("copy", 1, Int::plus)
            user.mergeLog(copy.choices, synced = true)
            store.sawCopy(logical.name, copy.items)
            store.mergedUpTo(peer.stream, copy.opsNext)
            tally.merged += copy.choices.size
        }
    }

    /**
     * This device's own entry ahead of its count means another install writes the same stream (this
     * one was copied): this one then starts a new stream.
     */
    private fun readEntry(file: AppDataFile, bytes: ByteArray?, stream: String, roster: Roster?): Boolean {
        val read = bytes?.let { key.read(FileKind.Device, file, it, roster) }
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
            // A newer app's entry is no damage: this app needs updating to read it. An earlier
            // app's is passed over.
            if (decoded == DeviceEntry.Decoded.Newer) newerApp = true
            return decoded == DeviceEntry.Decoded.Newer || decoded == DeviceEntry.Decoded.Older
        }
        store.read(file.id)
        if (entry.stream == stream && entry.seq > store.ownEntry().seq) {
            store.restartStream()
            return true
        }
        store.sawEntry(file.id, entry)
        return true
    }

    private fun push(stream: String): Int {
        val pending = store.unpublished()
        if (pending.isEmpty()) return 0
        val seq = store.nextSeq
        data.createSealed(key, Logical.ops(stream, seq), Batch(stream, pending.map { it.second }).encode(), signer)
        store.published(seq + 1, pending.last().first)
        return pending.size
    }

    private fun ownNames(stream: String): Set<String> =
        (store.batchesFrom..store.nextSeq).mapTo(mutableSetOf()) { key.nameOf(Logical.ops(stream, it).name) }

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
                parsedOrNull {
                    val root = JSONObject(String(plain))
                    if (root.optString("format") != FORMAT ||
                        DocumentVersion.of(root, VERSION, oldest = VERSION) != DocumentVersion.Readable
                    ) {
                        null
                    } else {
                        Batch(root.getString("stream"), ChoiceLogFile.opsFromJson(root.getJSONArray("ops")).first)
                    }
                }
        }
    }

    companion object {
        const val FORMAT = "lightview-choice-batch"

        const val VERSION = 5
        const val READ_VERSION = 5

        /**
         * Files downloaded at once, each through the app-data client's pacing: a first run
         * reads every other device's index and batch, at about a second each one by one.
         */
        private const val PARALLEL = 8
    }
}
