// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.store.TableChanges
import `in`.onpy.lightview.engine.user.db.Sync_index
import `in`.onpy.lightview.engine.user.db.Sync_item
import `in`.onpy.lightview.engine.user.db.Sync_peer
import `in`.onpy.lightview.engine.user.db.UserDatabase
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/**
 * What this device knows of Light View's app data in Drive, kept in `user.db` beside the
 * choices: a cache of Drive, filled as app data's changes come in ([ChoiceSync]), so each
 * stage asks it rather than Drive. Starting a stream afresh empties it, and the next sync
 * lists everything again.
 *
 * It owns the rollback rule: each device's highest entry values are kept and never
 * lowered, and an entry saying less is a rollback ([sawEntry]).
 */
class SyncStore(private val db: UserDatabase) {
    private val q = db.syncQueries
    private val state = db.userQueries

    val changes = TableChanges(q.items(), q.indexes(), q.peers(), q.filesOf(""))

    val epochChanges = TableChanges(q.epochs(), q.epochCards())

    /**
     * A device of the library as its entry says: [sealed] when written by a build of this
     * layout, which alone says [entry]; [rolledBack] when its entry went back to an older
     * state since it was last read.
     */
    data class Peer(
        val stream: String,
        val fileId: String,
        val name: String,
        val appVersion: String,
        val lastSeen: Instant,
        val sealed: Boolean,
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
            sealed_ = 1,
            entry = String(entry.encode()),
            top_seq = top.seq,
            top_ops = top.opsNext,
            top_copy = top.newestCopy,
            rolled_back = 0,
        )

    /**
     * Records a plain entry of a build before this layout: who, and when it last synced.
     * Anyone holding the app-data token can write one without the key, and one holds back
     * packs and copies ([holdingBack]) and names a device to the user, so only one of a
     * device this phone merged sealed batches from, that never wrote a sealed entry, is
     * taken; its name is cut to [PLAIN_NAME] characters, and a [lastSeen] past [now] counts
     * as now, so it holds back for [OLD_BUILD_WINDOW] at most.
     *
     * @return whether it was taken.
     */
    fun sawPlainEntry(fileId: String, stream: String, name: String, lastSeen: Instant, now: Instant): Boolean {
        val batches =
            q.batchesFrom(stream, 0).executeAsList().isNotEmpty() || q.mergedUpTo(stream).executeAsOneOrNull() != null
        if (!batches || q.top(stream).executeAsOneOrNull() != null) return false
        val shown = name.filter { !it.isISOControl() }.take(PLAIN_NAME)
        q.putPlainPeer(stream, fileId, shown, minOf(lastSeen, now).toEpochMilli())
        return true
    }

    /**
     * The device that holds back what a build too old for it would undo, if any: one seen in
     * the last [OLD_BUILD_WINDOW], other than [own], whose build is [behind]. By default,
     * this layout's packs and copies: held back by an entry that is plain, written by a build
     * before the pipeline, which reads every hex-named file as a batch of choices, so it
     * would download each pack past its daily limit; it must be updated first. Choices and
     * entries go on meanwhile.
     */
    fun holdingBack(now: Instant, own: String? = null, behind: (Peer) -> Boolean = { !it.sealed }): Peer? =
        peers().firstOrNull {
            it.stream != own && behind(it) && Duration.between(it.lastSeen, now) < OLD_BUILD_WINDOW
        }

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
            bytes.toList().chunked(ID_BYTES).map { id -> id.joinToString("") { "%02x".format(it) } }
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

    /** Forgets device [stream]: removed from the library, its legacy cards with it. */
    fun forgetPeer(stream: String) =
        db.transaction {
            q.forgetPeer(stream)
            q.forgetCards(stream)
        }

    // The library's key epochs and members.

    /**
     * The members at the newest generation of keyring version 2, as builds before key
     * epochs read them; null when there are none (version 1: nothing is signed).
     */
    fun legacyRoster(): Roster? =
        q
            .legacyRoster()
            .executeAsList()
            .associate { it.stream to it.sign_key }
            .takeIf { it.isNotEmpty() }
            ?.let(::Roster)

    /** An epoch file as read: its Drive file, bytes, and when this device first saw it. */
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
     * Files under [Epoch.PREFIX] the Keys stage refused: not an epoch or a card it could
     * open, or a library's marked deleted. Not read again, nor a change to the keys when the
     * changes show them again ([keysDue]). Held in memory only: after a restart each is read
     * once more.
     */
    private val refusedKeys: MutableSet<String> = ConcurrentHashMap.newKeySet()

    fun refuseKey(fileId: String) {
        refusedKeys += fileId
    }

    fun keyRefused(fileId: String): Boolean = fileId in refusedKeys

    /**
     * Whether a sync of choices met a change to the library's keys in Drive (an epoch, a
     * card, the keyring) that the Keys stage hasn't taken yet: until it has, nothing is
     * written under the key held. Kept, so a restart loses neither the change nor the stop.
     * Set by [ChoiceSync], cleared by [Keys] once it took the keys ([Keys.run]), and by starting a stream afresh.
     */
    var keysDue: Boolean
        get() = state.syncState().executeAsOne().keys_due != 0L
        set(due) {
            state.setKeysDue(if (due) 1 else 0)
        }

    /** Kept, so after a restart nothing is written before the Keys stage runs again. */
    var stop: SyncProblem?
        get() =
            state
                .syncState()
                .executeAsOne()
                .write_stop
                ?.let(SyncProblem::ofWire)
        set(problem) {
            require(problem?.stopsWrites != false) { "Not a problem that stops writes: $problem" }
            state.setWriteStop(problem?.wire)
        }

    /** Every writer checks it before writing. */
    val writesStopped: Boolean
        get() = state.syncState().executeAsOne().let { it.write_stop != null || it.keys_due != 0L }

    data class OwnEntry(val seq: Long, val fileId: String?, val at: Instant?, val kept: DeviceEntry?)

    fun ownEntry(): OwnEntry =
        state.syncState().executeAsOne().let { s ->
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
            state.syncState().executeAsOne().entry_seq
        }

    fun entryWritten(fileId: String, entry: DeviceEntry) =
        state.entryWritten(fileId, entry.lastSeen.toEpochMilli(), String(entry.encode()))

    private fun peerOf(p: Sync_peer) =
        Peer(
            stream = p.stream,
            fileId = p.file_id,
            name = p.name,
            appVersion = p.app_version,
            lastSeen = Instant.ofEpochMilli(p.last_seen),
            sealed = p.sealed_ != 0L,
            entry = p.entry?.let(DeviceEntry::ofKept),
            rolledBack = p.rolled_back != 0L,
        )

    private companion object {
        const val IN_DRIVE = 0L
        const val HERE = 1L
        const val UNREADABLE = 2L

        /** A device of an older build not seen for this long no longer holds back the layout. */
        val OLD_BUILD_WINDOW: Duration = Duration.ofDays(30)

        /** The most of a plain entry's name kept, and so shown. */
        const val PLAIN_NAME = 40
        const val HEX = 16
        const val ID_BYTES = 16
    }
}
