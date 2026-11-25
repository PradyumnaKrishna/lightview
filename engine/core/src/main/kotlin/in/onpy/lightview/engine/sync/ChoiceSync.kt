// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.io.DocumentVersion
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.user.ChoiceLogFile
import `in`.onpy.lightview.engine.user.UserData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.json.JSONException
import org.json.JSONObject
import java.time.Clock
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
 * A run reads what changed since the last, a page at a time, keeping its place after each
 * ([UserData.syncState]'s page token; a first run lists everything), classifying each file
 * by its tag ([DataKey.kindOf]): device entries
 * are kept in [store] and checked for a rollback, indexes kept, batches merged. Files are
 * downloaded [PARALLEL] at a time and taken in order, entries, then batches, then indexes,
 * so the user's choices come in before the packs' indexes on a first run. Once the
 * library signs, a file whose writer is no member waits, and one not signed by its writer
 * is refused ([DataKey.read]). It then
 * publishes this device's unpublished operations as one batch, and writes this device's
 * entry when due ([DeviceEntries]). A mark that the library was deleted ([Deletion]) ends
 * the run before anything is read or published, stops writes ([SyncStore.stop]) and clears
 * what is left of the library ([Deletion.sweep]); while
 * writes are stopped, a run does nothing. A change to the library's keys the Keys stage hasn't read
 * (an epoch or a card) is kept as due ([SyncStore.keysDue]) and ends the run
 * after its page, publishing nothing: another device may have removed this one or rotated
 * the key, and nothing is written under a key that may be superseded until the Keys stage
 * has run. Failures to reach Drive are
 * [in.onpy.lightview.engine.source.SourceException]s; what was done before one stays done.
 */
class ChoiceSync(
    private val data: AppData,
    private val key: DataKey,
    private val user: UserData,
    private val store: SyncStore,
    device: DeviceInfo,
    clock: Clock,
    private val signer: DeviceKeys? = null,
    /**
     * The members now, once the library signs (the head epoch's, §10.9): what others wrote
     * is checked against them. Null before, when nothing is signed.
     */
    private val roster: Roster? = null,
    head: String? = null,
) {
    private val entries = DeviceEntries(data, key, user, store, device, clock, signer, head)

    /**
     * What a run did: operations merged from other devices and published from this one, and
     * files refused; [stopped] when it was cancelled while reading, and nothing was published.
     * [rolledBack] names a device whose entry went back to an older state; [newerApp] when a
     * file (an entry, batch, index or copy) was written by a newer app than this one, which
     * can't read it: not counted as [damaged]. [stop] is what stops writes to the library
     * ([SyncStore.stop]): the mark that it was deleted, met in the changes, or a stop in force
     * before the run, which then read nothing; nothing was published, and nothing may be. [keysDue] when
     * the library's keys changed in Drive since the Keys stage last ran ([SyncStore.keysDue]):
     * nothing was published, and the Keys stage is to run before the next run. [read] counts
     * the files downloaded by what they are (`entry`, `batch`, `index`, `copy`),
     * so a slow first run shows what it read.
     */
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
     * @param stopped asked before each few files ([PARALLEL]); true ends the run there, and nothing is published.
     *   What was merged stays, and so does the position in Drive's changes after each page
     *   taken whole: the next run reads on from the page in hand (merging twice changes nothing).
     */
    fun run(stopped: () -> Boolean = { false }): Report {
        store.stop?.let { return Report(0, 0, 0, 0, stop = it) }
        if (user.syncState().stream.isEmpty()) user.startSyncStream(UUID.randomUUID().toString())
        val stream = user.syncState().stream
        newerApp = false
        deleted = null
        // Choices held back as dated ahead whose time came, from earlier runs.
        user.releaseHeld()
        val tally = Tally()
        val finished = pull(stream, tally, stopped)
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
        if (user.syncState().stream != stream) return run(stopped)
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

    /**
     * Merges every file other devices wrote since the last run, a page of Drive's changes at
     * a time, keeping the position after each page (a first run lists everything first), then
     * what waited and the copies of devices whose batches were missed ([mergeMissed]). A page
     * that brings a change to the library's keys ([SyncStore.keysDue]) is the last. False
     * when [stopped] part-way.
     */
    private fun pull(stream: String, tally: Tally, stopped: () -> Boolean): Boolean {
        var token =
            user.syncState().page_token
                // The token first: a file written while listing shows in the changes after it, never missed.
                ?: data.startToken().also { start ->
                    if (!take(data.list(), emptyList(), stream, tally, stopped)) return false
                    // This stream was started afresh (its entry was ahead): the run starts over.
                    if (user.syncState().stream != stream) return true
                    user.setSyncPageToken(start)
                }
        do {
            val page = data.changes(token)
            if (!take(page.changed, page.removed, stream, tally, stopped)) return false
            if (user.syncState().stream != stream) return true
            user.setSyncPageToken(page.next)
            token = page.next
        } while (page.more && !store.keysDue)
        // The keys changed: what waited, and missed copies, are read under the members and key the Keys stage takes.
        if (store.keysDue) return true
        if (roster != null) {
            for (id in store.waiting(stamp())) {
                if (stopped()) return false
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
     * Takes one page of changes, or a first run's listing: files [changed] read as their tag
     * says ([DataKey.kindOf]) and files [removed] forgotten. Batches merged before and
     * indexes read before, by their Drive file ([SyncStore.knowsFile]), aren't read again, so a page or
     * listing taken again after a stop costs little. An epoch or card the Keys stage hasn't
     * read is kept as due ([SyncStore.keysDue]) before the page's place is, so the change is
     * never lost. False when [stopped] part-way, or the library's mark
     * of deletion is among them ([deleted]), before anything is read.
     */
    private fun take(
        changed: List<AppDataFile>,
        removed: List<String>,
        stream: String,
        tally: Tally,
        stopped: () -> Boolean,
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
            if (stopped()) return false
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
                        try {
                            Fetched(file, kind, data.read(file.id, kind.most), gone = false)
                        } catch (e: SourceException) {
                            if (e.error != SourceError.NotFound) throw e
                            Fetched(file, kind, null, gone = true)
                        }
                    }
                }.awaitAll()
        }

    private fun stamp(): String = "${key.id}|${roster?.stamp}"

    /** Reads one file of another device's, of [kind]. */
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

    /**
     * Counts a document that opened but didn't decode: one a newer app wrote ([DocumentVersion.Newer]
     * than [version]) needs this app updated, one an earlier app wrote is passed over, and any
     * other is damaged.
     */
    private fun unreadable(plain: ByteArray, version: Int, tally: Tally) {
        val judged =
            try {
                JSONObject(String(plain)).let { root ->
                    DocumentVersion.of(root, version, oldest = version).takeIf { root.has("version") }
                }
            } catch (_: JSONException) {
                null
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
            val bytes =
                try {
                    data.read(file.id, FileKind.Copy.most)
                } catch (e: SourceException) {
                    if (e.error != SourceError.NotFound) throw e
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
     * Reads a device's entry, [bytes] of [file] (null when too large), into [store] as [roster] allows; false when it is damaged. One
     * that waits is read again later; while it is sealed under a generation not held, it is
     * unreadable, so nothing is expired meanwhile. This device's own entry ahead of its count means another install
     * writes the same stream (this one was copied): this one then starts a new stream.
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

    /** The Drive names of the batches this device wrote that are still there. */
    private fun ownNames(stream: String): Set<String> {
        val state = user.syncState()
        return (state.batches_from..state.next_seq).mapTo(mutableSetOf()) { key.nameOf(Logical.ops(stream, it).name) }
    }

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
