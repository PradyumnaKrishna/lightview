// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup.sync.state

import `in`.onpy.lightview.engine.backup.sync.SyncProblem
import `in`.onpy.lightview.engine.backup.sync.crypto.Epoch
import `in`.onpy.lightview.engine.backup.sync.crypto.Member
import `in`.onpy.lightview.engine.backup.sync.format.DeviceEntry
import `in`.onpy.lightview.engine.backup.sync.format.FileKind
import `in`.onpy.lightview.engine.backup.sync.format.ItemKind
import `in`.onpy.lightview.engine.backup.sync.format.Logical
import `in`.onpy.lightview.engine.backup.sync.format.PackIndex
import `in`.onpy.lightview.engine.backup.sync.space.AppDataFile
import `in`.onpy.lightview.engine.data.choices.LoggedOp
import `in`.onpy.lightview.engine.data.db.TableChanges
import `in`.onpy.lightview.engine.user.db.Sync_index
import `in`.onpy.lightview.engine.user.db.Sync_item
import `in`.onpy.lightview.engine.user.db.Sync_peer
import `in`.onpy.lightview.engine.user.db.UserDatabase
import java.time.Instant
import java.util.UUID

/**
 * A cache of Drive in `user.db`, so each stage asks it rather than Drive. It owns the rollback
 * rule: each device's highest entry values are kept and never lowered.
 */
class SyncStore(private val db: UserDatabase) {
    private val q = db.syncQueries
    private val state = db.userQueries

    val changes = TableChanges(q.items(), q.indexes(), q.peers(), q.filesOf(""))

    val epochChanges = TableChanges(q.epochs(), q.epochCards())

    data class Peer(
        val stream: String,
        val fileId: String,
        val name: String,
        val appVersion: String,
        val lastSeen: Instant,
        val entry: DeviceEntry?,
        val rolledBack: Boolean,
    )

    fun peers(): List<Peer> = q.peers().executeAsList().map(::peerOf)

    /**
     * On a rollback only that is recorded, never its older values, so nothing is undone on its
     * word. The highest values outlive the entry's file, so an older entry put back is caught too.
     * An epoch on another branch is a fork the device moved off, not a rollback.
     */
    fun sawEntry(fileId: String, entry: DeviceEntry): Boolean =
        db.transactionWithResult {
            val known = q.peer(entry.stream).executeAsOneOrNull()
            val row = q.top(entry.stream).executeAsOneOrNull()
            val top = row?.let { DeviceEntry.Top(it.seq, it.ops, it.copy) }
            val back = (top != null && entry.wentBack(top)) || olderEpoch(entry.head, row?.head)
            if (back) {
                // Known here, or only by its highest values once its file went.
                q.putPeer(
                    known?.copy(rolled_back = 1) ?: peerRow(fileId, entry, top!!).copy(rolled_back = 1, entry = null),
                )
            } else {
                val highest = (top ?: DeviceEntry.Top(-1, -1, -1)).max(entry)
                q.putTop(entry.stream, highest.seq, highest.opsNext, highest.newestCopy, entry.head ?: row?.head)
                q.putPeer(peerRow(fileId, entry, highest))
            }
            back
        }

    private fun olderEpoch(said: String?, seen: String?): Boolean {
        if (said == null || seen == null || said == seen) return false
        var at: String? = q.epochParent(seen).executeAsOneOrNull()?.parent
        while (at != null) {
            if (at == said) return true
            at = q.epochParent(at).executeAsOneOrNull()?.parent
        }
        return false
    }

    private fun peerRow(fileId: String, entry: DeviceEntry, top: DeviceEntry.Top) =
        Sync_peer(
            stream = entry.stream,
            file_id = fileId,
            name = entry.info.name,
            app_version = entry.info.appVersion,
            last_seen = entry.lastSeen.toEpochMilli(),
            entry = String(entry.encode()),
            top_seq = top.seq,
            top_ops = top.opsNext,
            top_copy = top.newestCopy,
            rolled_back = 0,
        )

    fun rolledBack(): Peer? = peers().firstOrNull { it.rolledBack }

    fun forgetFiles(ids: Collection<String>) =
        db.transaction {
            ids.forEach {
                q.forgetPeerFile(it)
                q.forgetUnreadable(it)
                q.forgetFile(it)
                q.forgetWaiting(it)
                q.indexOfFile(it).executeAsOneOrNull()?.let(q::forgetIndex)
            }
        }

    fun sawFile(file: AppDataFile, kind: FileKind) = q.putFile(file.id, file.name, kind.wire, file.size)

    fun knowsFile(fileId: String): Boolean = q.fileKnown(fileId).executeAsOneOrNull() != null

    fun knowsIndex(fileId: String): Boolean = q.indexOfFile(fileId).executeAsOneOrNull() != null

    fun fileNamed(name: String): String? = q.fileNamed(name).executeAsOneOrNull()?.file_id

    fun sawIndex(fileId: String, index: PackIndex, here: Boolean = false) =
        db.transaction {
            q.putIndex(
                Sync_index(
                    index.pack.name,
                    fileId,
                    index.pack.stream,
                    index.pack.n,
                    index.bytes,
                    index.md5,
                    index.at.toEpochMilli(),
                ),
            )
            index.items.forEach {
                q.putItem(
                    Sync_item(
                        it.id,
                        index.pack.name,
                        it.fingerprint,
                        it.kind.wire,
                        it.version,
                        it.offset,
                        it.length,
                        it.month,
                        it.hint,
                        if (here) HERE else IN_DRIVE,
                    ),
                )
            }
        }

    data class Pack(val name: Logical, val indexFile: String, val bytes: Long, val md5: String, val at: Instant)

    fun packs(): List<Pack> =
        q.indexes().executeAsList().map {
            Pack(
                Logical.parse(it.pack)!!,
                it.file_id,
                it.bytes,
                it.md5,
                Instant.ofEpochMilli(it.at),
            )
        }

    data class Item(
        val id: String,
        val pack: String,
        val fingerprint: String,
        val kind: ItemKind,
        val version: Long,
        val start: Long,
        val length: Long,
        val month: String,
        val hint: String?,
        val here: Boolean,
        val unreadable: Boolean,
    )

    /** An item in two packs is listed twice. */
    fun items(): List<Item> = q.items().executeAsList().mapNotNull(::itemOf)

    fun itemsOf(pack: String): List<Item> = q.itemsOf(pack).executeAsList().mapNotNull(::itemOf)

    fun itemHere(id: String) = q.setItemState(HERE, id, null)

    /** It is read from elsewhere, or its file is read instead. */
    fun itemUnreadable(id: String, pack: String) = q.setItemState(UNREADABLE, id, pack)

    fun batchMerged(stream: String, seq: Long) = q.batchMerged(stream, seq)

    fun mergedUpTo(stream: String, upto: Long) = q.setMergedUpTo(stream, upto)

    fun mergedThrough(stream: String): Long {
        var next = q.mergedUpTo(stream).executeAsOneOrNull() ?: 0
        for (seq in q.batchesFrom(stream, next).executeAsList()) {
            if (seq != next) break
            next++
        }
        return next
    }

    /** Kept, as copies never change. */
    fun sawCopy(name: String, items: Collection<String>) =
        q.putCopy(name, items.sorted().flatMap { hex -> hex.chunked(2).map { it.toInt(HEX).toByte() } }.toByteArray())

    fun copyItems(name: String): List<String>? =
        q.copyItems(name).executeAsOneOrNull()?.let { bytes ->
            bytes.toHexString().chunked(2 * ID_BYTES)
        }

    fun forgetCopy(name: String) = q.forgetCopy(name)

    fun journal(fileId: String, name: String) = q.journal(fileId, name)

    fun journaled(): List<Pair<String, String>> = q.journaled().executeAsList().map { it.file_id to it.name }

    fun deleted(fileId: String) =
        db.transaction {
            q.deleted(fileId)
            q.forgetFile(fileId)
            q.indexOfFile(fileId).executeAsOneOrNull()?.let(q::forgetIndex)
        }

    fun files(kind: FileKind): List<Pair<String, String>> =
        q.filesOf(kind.wire).executeAsList().map {
            it.file_id to
                it.name
        }

    /** Counted before the pack is uploaded, so no two share one. */
    fun nextPack(): Long = q.nextPack().executeAsOne() - 1

    private fun itemOf(i: Sync_item): Item? =
        ItemKind.entries.firstOrNull { it.wire == i.kind }?.let { kind ->
            Item(
                i.id,
                i.pack,
                i.fingerprint,
                kind,
                i.version,
                i.start,
                i.length,
                i.month,
                i.hint,
                i.state == HERE,
                i.state == UNREADABLE,
            )
        }

    fun forgetPeer(stream: String) = q.forgetPeer(stream)

    data class EpochFile(val id: String, val fileId: String, val bytes: ByteArray, val firstSeen: Instant)

    fun epochs(): Map<String, EpochFile> =
        q.epochs().executeAsList().associate {
            it.id to EpochFile(it.id, it.file_id, it.bytes, Instant.ofEpochMilli(it.first_seen))
        }

    fun sawEpoch(epoch: Epoch, fileId: String, now: Instant) =
        q.putEpoch(epoch.id, fileId, epoch.parent, epoch.bytes, now.toEpochMilli())

    /** Signatures are not checked: [head] is one this device took. */
    fun removedBy(head: String): Map<String, Instant> {
        val epochs = epochs()
        val removed = mutableMapOf<String, Instant>()
        var id: String? = head
        while (id != null) {
            val file = epochs[id] ?: break
            val epoch = Epoch.parse(Epoch.PREFIX + id, file.bytes) ?: break
            // Walked from the head back, so the earliest removal is seen last.
            epoch.removed.forEach { removed[it] = file.firstSeen }
            id = epoch.parent
        }
        return removed
    }

    fun forgetEpoch(id: String) = q.forgetEpoch(id)

    data class EpochCardFile(val fileId: String, val epoch: String, val member: Member)

    fun epochCards(): List<EpochCardFile> =
        q.epochCards().executeAsList().map {
            EpochCardFile(it.file_id, it.epoch, Member(it.stream, it.sign_key, it.box_key))
        }

    fun sawEpochCard(fileId: String, epoch: String, member: Member) =
        q.putEpochCard(fileId, epoch, member.stream, member.signKey, member.boxKey)

    fun forgetEpochCard(fileId: String) = q.forgetEpochCard(fileId)

    fun wait(fileId: String, stamp: String) = q.putWaiting(fileId, stamp)

    fun waiting(stamp: String): List<String> = q.waitingNot(stamp).executeAsList()

    fun waitsUnder(fileId: String, stamp: String): Boolean = q.waitsUnder(fileId, stamp).executeAsOneOrNull() != null

    fun doneWaiting(fileId: String) = q.forgetWaiting(fileId)

    fun unreadable(fileId: String, kind: FileKind) = q.putUnreadable(fileId, kind.wire)

    fun read(fileId: String) = q.forgetUnreadable(fileId)

    fun anyUnreadable(): Boolean = q.unreadable().executeAsList().isNotEmpty()

    /**
     * Kept, so a restart loses neither the change nor the stop: until it is taken, nothing is
     * written under the key held.
     */
    var keysDue: Boolean
        get() = row().keys_due != 0L
        set(due) {
            state.setKeysDue(if (due) 1 else 0)
        }

    /** Kept, so after a restart nothing is written before the Keys stage runs again. */
    var stop: SyncProblem?
        get() =
            row()
                .write_stop
                ?.let(SyncProblem::ofWire)
        set(problem) {
            require(problem?.stopsWrites != false) { "Not a problem that stops writes: $problem" }
            state.setWriteStop(problem?.wire)
        }

    /** Every writer checks it before writing. */
    val writesStopped: Boolean
        get() = row().let { it.write_stop != null || it.keys_due != 0L }

    private fun row() = state.syncState().executeAsOne()

    /** Also its device ID; empty while none is started. */
    fun stream(): String = row().stream

    fun ensureStream(): String = stream().ifEmpty { UUID.randomUUID().toString().also(::restartStream) }

    /** Everything held here of Drive is forgotten, to be learnt again from listing it. An empty [stream] ends it. */
    fun restartStream(stream: String = UUID.randomUUID().toString()) = state.startStream(stream)

    val library: String?
        get() = row().library

    /**
     * Another library starts the state afresh, as what it says was about the other library's
     * folder. Returns the old entry's Drive file for the caller to delete.
     */
    fun joinedLibrary(libraryId: String): String? =
        db.transactionWithResult {
            val before = row()
            if (before.library == libraryId) return@transactionWithResult null
            state.startStream("")
            state.setLibrary(libraryId)
            before.entry_file
        }

    /** Null until a first listing is taken whole. */
    var pageToken: String?
        get() = row().page_token
        set(token) {
            state.setPageToken(token)
        }

    val nextSeq: Long
        get() = row().next_seq

    val batchesFrom: Long
        get() = row().batches_from

    fun batchesGoneBefore(seq: Long) = state.batchesGoneBefore(seq)

    val packsNumbered: Long
        get() = row().pack_next

    fun unpublished(): List<Pair<Long, LoggedOp>> =
        state.unpublished(row().published).executeAsList().map {
            it.row to LoggedOp(it.id, it.at, it.n, it.origin, it.subject, it.field_, it.item, it.value_)
        }

    fun published(nextSeq: Long, upTo: Long) = state.published(nextSeq, upTo)

    var lastSynced: Instant?
        get() = row().last_synced?.let(Instant::ofEpochMilli)
        set(at) {
            state.setLastSynced(at?.toEpochMilli())
        }

    data class OwnEntry(val seq: Long, val fileId: String?, val at: Instant?, val kept: DeviceEntry?)

    fun ownEntry(): OwnEntry =
        row().let { s ->
            OwnEntry(
                s.entry_seq,
                s.entry_file,
                s.entry_at?.let(Instant::ofEpochMilli),
                s.entry_kept?.let(DeviceEntry::ofKept),
            )
        }

    /** Counted before the entry is uploaded, so no two writes share a seq. */
    fun nextEntrySeq(): Long =
        db.transactionWithResult {
            state.nextEntrySeq()
            row().entry_seq
        }

    fun entryWritten(fileId: String, entry: DeviceEntry) =
        state.entryWritten(fileId, entry.lastSeen.toEpochMilli(), String(entry.encode()))

    fun await(library: String, milestones: Collection<Milestone>) =
        db.transaction { milestones.forEach { q.awaitMilestone(library, it.wire) } }

    /** True the first time only, after a restart too. */
    fun reached(library: String, milestone: Milestone): Boolean =
        db.transactionWithResult {
            val first =
                when (q.milestone(library, milestone.wire).executeAsOneOrNull()) {
                    null -> !milestone.awaited
                    AWAITED, BEGUN -> true
                    else -> false
                }
            if (first) q.reachMilestone(library, milestone.wire)
            first
        }

    /**
     * Before the library is complete a fetch only marks it begun, so a device that joined before
     * anything was listed is told when its fetching ends; with nothing fetched it settles untold.
     */
    fun fetchedContents(library: String, fetched: Boolean, complete: () -> Boolean): Boolean =
        db.transactionWithResult {
            val milestone = Milestone.ContentsRestored.wire
            if (fetched) q.beginMilestone(library, milestone)
            val state = q.milestone(library, milestone).executeAsOneOrNull()
            if ((state != AWAITED && state != BEGUN) || !complete()) return@transactionWithResult false
            q.reachMilestone(library, milestone)
            state == BEGUN
        }

    private fun peerOf(p: Sync_peer) =
        Peer(
            stream = p.stream,
            fileId = p.file_id,
            name = p.name,
            appVersion = p.app_version,
            lastSeen = Instant.ofEpochMilli(p.last_seen),
            entry = p.entry?.let(DeviceEntry::ofKept),
            rolledBack = p.rolled_back != 0L,
        )

    private companion object {
        const val IN_DRIVE = 0L
        const val HERE = 1L
        const val UNREADABLE = 2L

        // A milestone's row (sync_milestone.reached): awaited, or awaited with some of it done here.
        const val AWAITED = 0L
        const val BEGUN = 2L
        const val HEX = 16
        const val ID_BYTES = 16
    }
}

/**
 * Told once per library, never per run, so turning sync off and on in the same library doesn't tell
 * it again. An [awaited] one is reached only after [SyncStore.await].
 */
enum class Milestone(val wire: String, val awaited: Boolean) {
    CollectionsReady("collectionsReady", awaited = true),

    /** Settled untold when there was nothing to fetch. */
    ContentsRestored("contentsRestored", awaited = true),

    BackedUp("backedUp", awaited = false),
}
