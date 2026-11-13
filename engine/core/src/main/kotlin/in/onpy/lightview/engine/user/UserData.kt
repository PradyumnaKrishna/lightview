// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.user

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.db.User_album
import `in`.onpy.lightview.engine.catalog.db.User_album_item
import `in`.onpy.lightview.engine.user.db.Album
import `in`.onpy.lightview.engine.user.db.Choice_clock
import `in`.onpy.lightview.engine.user.db.Choice_op
import `in`.onpy.lightview.engine.user.db.Sync_state
import `in`.onpy.lightview.engine.user.db.UserDatabase
import java.time.Clock
import java.time.Instant
import java.util.UUID

enum class Mark(val dbValue: String) {
    Favorite("favorite"),
    Archived("archived"),
    Hidden("hidden"),
}

@JvmInline
value class AlbumName private constructor(val value: String) {
    companion object {
        const val MAX_LENGTH = 100

        fun parse(raw: String): AlbumName? =
            raw.trim().takeIf { it.isNotEmpty() && it.length <= MAX_LENGTH }?.let(::AlbumName)
    }
}

enum class AlbumResult { Done, NotFound }

/**
 * The only writer of `user.db` and of its copy in the catalog.
 *
 * Every change is an operation appended to a log that is never deleted, stamped by a hybrid logical
 * clock; per key the largest (at, n, id) wins and is folded into the state tables in the same
 * transaction. So merging logs is idempotent, and an unhide or a deletion propagates like any choice.
 *
 * Each write commits to `user.db` first, bumping its generation, then copies to the catalog and records
 * the generation copied; after a crash in between, [syncMirror] refills the copy.
 */
class UserData(
    private val user: UserDatabase,
    private val catalog: CatalogDatabase,
    private val clock: Clock = Clock.systemUTC(),
    private val newOrigin: () -> String = { UUID.randomUUID().toString() },
) {
    private val choices = user.userQueries
    private val mirror = catalog.userMirrorQueries
    private val lock = Any()

    /**
     * One operation: [field] of [subject] (and [obj] for an album's item) set to [value].
     * [id] and [at] are given for operations from elsewhere (an import, a carried choice),
     * so the same operation always has the same ID; local ones get both here.
     */
    private data class Op(
        val subject: String,
        val field: String,
        val obj: String = "",
        val value: String?,
        val id: String? = null,
        val at: Long? = null,
        val n: Long = 0,
        val origin: String? = null,
    )

    enum class MirrorSync { Unchanged, Refilled }

    /** Makes the catalog's copy match `user.db`; run when the engine opens. */
    fun syncMirror(): MirrorSync =
        synchronized(lock) {
            if (mirror.generation().executeAsOne() == choices.generation().executeAsOne()) return MirrorSync.Unchanged
            refill()
            MirrorSync.Refilled
        }

    /** Sets or clears [mark] on [fingerprints]. */
    fun mark(fingerprints: Set<Fingerprint>, mark: Mark, on: Boolean) {
        if (fingerprints.isEmpty()) return
        val hexes = fingerprints.map { it.hex }
        write(
            hexes.map { Op(it, mark.dbValue, value = if (on) ON else OFF) },
            copy = {
                hexes.chunked(CHUNK).forEach { chunk ->
                    mirror.removeMarksFor(chunk)
                    choices.marksFor(chunk).executeAsList().forEach { mirror.putMark(it.fingerprint, it.kind) }
                }
            },
        )
    }

    /** Which of [fingerprints] carry [mark] now. */
    fun marked(fingerprints: Set<Fingerprint>, mark: Mark): Set<Fingerprint> =
        fingerprints
            .map { it.hex }
            .chunked(CHUNK)
            .flatMap { choices.marksFor(it).executeAsList() }
            .filter { it.kind == mark.dbValue }
            .mapTo(mutableSetOf()) { Fingerprint(it.fingerprint) }

    /** Creates an empty album and returns its ID. */
    fun createAlbum(name: AlbumName): String {
        val id = UUID.randomUUID().toString()
        write(listOf(Op(id, ALBUM, value = ON), Op(id, NAME, value = name.value)), copy = { copyAlbum(id) })
        return id
    }

    fun renameAlbum(id: String, name: AlbumName): AlbumResult = albumWrite(id, listOf(Op(id, NAME, value = name.value)))

    /** Items stay in the log, so undeleting the album brings them back. */
    fun deleteAlbum(id: String): AlbumResult = albumWrite(id, listOf(Op(id, ALBUM, value = OFF)))

    fun addToAlbum(id: String, fingerprints: Set<Fingerprint>): AlbumResult =
        albumWrite(id, fingerprints.map { Op(id, ITEM, it.hex, ON) })

    fun removeFromAlbum(id: String, fingerprints: Set<Fingerprint>): AlbumResult =
        albumWrite(id, fingerprints.map { Op(id, ITEM, it.hex, OFF) })

    /** Null goes back to the newest item. */
    fun setAlbumCover(id: String, cover: Fingerprint?): AlbumResult =
        albumWrite(id, listOf(Op(id, COVER, value = cover?.hex)))

    /**
     * A file edited in place keeps its marks and albums. Operation IDs are fixed by the pair, so repeating
     * it adds nothing; [from]'s choices stay until [releaseUnreferenced].
     */
    fun carryOver(from: Fingerprint, to: Fingerprint) =
        synchronized(lock) {
            if (from == to || !choices.hasChoices(from.hex).executeAsOne()) return@synchronized
            val (marks, albums) = choicesOf(from.hex)
            val ops =
                marks.map { Op(to.hex, it, value = ON, id = carried(from, to, it)) } +
                    albums.items.map { Op(it, ITEM, to.hex, ON, id = carried(from, to, "item:$it")) } +
                    albums.covers.map { Op(it, COVER, value = to.hex, id = carried(from, to, "cover:$it")) }
            write(ops, copy = { copyChoicesOf(listOf(from.hex, to.hex), albums.items + albums.covers) })
        }

    /**
     * Clears the choices for those of [fingerprints] no catalog asset still has,
     * present or missing; an unchanged copy elsewhere keeps them. Clean-up on this
     * phone, not the user's choice: its operations never leave in an export, so another
     * phone that still has the file keeps its choices. Returns how many were cleared.
     */
    fun releaseUnreferenced(fingerprints: Collection<Fingerprint>): Int =
        synchronized(lock) {
            val hexes = fingerprints.map { it.hex }.toSet()
            if (hexes.isEmpty()) return@synchronized 0
            val referenced =
                hexes
                    .chunked(CHUNK)
                    .flatMap {
                        catalog.assetMetadataQueries.referencedFingerprints(it).executeAsList().mapNotNull { r ->
                            r.fingerprint
                        }
                    }.toSet()
            val released = (hexes - referenced).filter { choices.hasChoices(it).executeAsOne() }
            if (released.isEmpty()) return@synchronized 0
            val touched = mutableSetOf<String>()
            val ops =
                released.flatMap { hex ->
                    val (marks, albums) = choicesOf(hex)
                    touched += albums.items + albums.covers
                    marks.map { Op(hex, it, value = OFF, origin = LOCAL) } +
                        albums.items.map { Op(it, ITEM, hex, OFF, origin = LOCAL) } +
                        albums.covers.map { Op(it, COVER, value = null, origin = LOCAL) }
                }
            write(ops, copy = { copyChoicesOf(released, touched) })
            released.size
        }

    private data class AlbumsOf(val items: List<String>, val covers: List<String>)

    private fun choicesOf(hex: String): Pair<List<String>, AlbumsOf> =
        choices.marksFor(listOf(hex)).executeAsList().map { it.kind } to
            AlbumsOf(choices.albumsHolding(hex).executeAsList(), choices.albumsCovering(hex).executeAsList())

    private fun copyChoicesOf(fingerprints: Collection<String>, albums: Collection<String>) {
        fingerprints.chunked(CHUNK).forEach { chunk ->
            mirror.removeMarksFor(chunk)
            choices.marksFor(chunk).executeAsList().forEach { mirror.putMark(it.fingerprint, it.kind) }
        }
        albums.toSet().forEach(::copyAlbum)
    }

    fun snapshot(): UserState =
        synchronized(lock) {
            user.transactionWithResult {
                val items = choices.albumItems().executeAsList().groupBy { it.album_id }
                UserState(
                    marks =
                        choices.marks().executeAsList().map { m ->
                            MarkEntry(
                                Fingerprint(m.fingerprint),
                                Mark.entries.first { it.dbValue == m.kind },
                                m.marked_at,
                            )
                        },
                    albums =
                        choices.albums().executeAsList().map { a ->
                            AlbumEntry(
                                id = a.id,
                                name = AlbumName.parse(a.name) ?: AlbumName.parse(UNNAMED)!!,
                                cover = a.cover?.let(::Fingerprint),
                                createdAt = a.created_at,
                                updatedAt = a.updated_at,
                                items =
                                    items[a.id].orEmpty().map {
                                        AlbumItemEntry(
                                            Fingerprint(it.fingerprint),
                                            it.added_at,
                                        )
                                    },
                            )
                        },
                )
            }
        }

    data class MergeReport(
        val marksAdded: Int,
        val albumsAdded: Int,
        val albumItemsAdded: Int,
        val matched: Int,
        /** No indexed file has these yet; they attach as indexing finds them. */
        val waiting: Int,
        /** Operations on fields this version doesn't know, left out. */
        val skipped: Int = 0,
    )

    data class LoggedOp(
        val id: String,
        val at: Long,
        val n: Long,
        val origin: String,
        val subject: String,
        val field: String,
        val item: String,
        val value: String?,
    )

    /** The log, oldest first, but this phone's own clean-up: what a backup's choices carry. */
    fun log(): List<LoggedOp> =
        choices.allOps().executeAsList().filter { it.origin != LOCAL }.map {
            LoggedOp(it.id, it.at, it.n, it.origin, it.subject, it.field_, it.item, it.value_)
        }

    data class FileCounts(val marks: Int, val albums: Int)

    fun describe(ops: List<LoggedOp>): FileCounts =
        FileCounts(
            marks = ops.filter { it.field in MARK_FIELDS }.distinctBy { it.subject }.size,
            albums = ops.filter { it.field == NAME }.distinctBy { it.subject }.size,
        )

    /**
     * Adds a log exported from this or another install: operations already here (by ID)
     * add nothing, and each key keeps its newest operation. Malformed operations are left
     * out and counted in [MergeReport.skipped]; ones on fields this version doesn't know
     * are kept in the log, unfolded, so a newer version's choices survive a round trip.
     *
     * @param synced the operations came from another device through Drive sync: this one
     *   never publishes them again.
     */
    fun mergeLog(ops: List<LoggedOp>, synced: Boolean = false): MergeReport {
        val (valid, malformed) = ops.partition { it.field !in FIELDS || it.isWellFormed() }
        val report =
            merged(
                valid.map {
                    Op(
                        it.subject,
                        it.field,
                        it.item,
                        it.value,
                        id = it.id,
                        at = it.at,
                        n = it.n,
                        origin = it.origin,
                    )
                },
                valid
                    .filter { it.field in FIELDS }
                    .mapNotNull {
                        if (it.field in
                            MARK_FIELDS
                        ) {
                            it.subject
                        } else {
                            it.item.ifEmpty { null }
                        }
                    }.distinct(),
                synced,
            )
        return report.copy(skipped = malformed.size)
    }

    private fun LoggedOp.isWellFormed(): Boolean =
        when (field) {
            in MARK_FIELDS -> Fingerprint.isValid(subject) && item.isEmpty() && value in SWITCH
            ALBUM -> item.isEmpty() && value in SWITCH
            NAME -> item.isEmpty() && value != null && AlbumName.parse(value) != null
            COVER -> item.isEmpty() && (value == null || Fingerprint.isValid(value))
            ITEM -> Fingerprint.isValid(item) && value in SWITCH
            else -> false
        }

    /**
     * Logs [ops] and reports what the user gains, counted on the choices themselves: the
     * log may grow (the same fact under another operation's ID) while nothing changes.
     */
    private fun merged(ops: List<Op>, fingerprints: List<String>, synced: Boolean): MergeReport {
        val before = snapshot()
        write(ops, copy = ::copyAll, synced = synced)
        val after = snapshot()
        val added = { of: (UserState) -> Set<Any> -> (of(after) - of(before)).size }
        val matched =
            fingerprints.chunked(CHUNK).sumOf {
                catalog.assetMetadataQueries
                    .referencedFingerprints(it)
                    .executeAsList()
                    .size
            }
        return MergeReport(
            marksAdded = added { st -> st.marks.map { it.fingerprint to it.mark }.toSet() },
            albumsAdded = added { st -> st.albums.map { it.id }.toSet() },
            albumItemsAdded = added { st -> st.albums.flatMap { a -> a.items.map { a.id to it.fingerprint } }.toSet() },
            matched = matched,
            waiting = fingerprints.size - matched,
        )
    }

    // Drive sync's view of the log (ChoiceSync); its state lives in user.db beside the log.

    /** Where Drive sync is up to. */
    fun syncState(): Sync_state = choices.syncState().executeAsOne()

    /** Starts this device's stream of batches as [stream]: nothing published, everything read again. */
    fun startSyncStream(stream: String) = choices.startStream(stream)

    /**
     * Ties the sync state to the library whose keyring is [keyId]. Joining another library
     * than the one the state was built against starts afresh, since what it says was
     * published, read or already in Drive was about the other library's folder. A state
     * kept before the library was recorded is taken as this library's, so
     * an upgraded device doesn't read and send every pack again.
     *
     * @return the Drive file of this device's entry in the state started afresh, for the
     *   caller to delete so the library's devices don't list one that no longer syncs; null
     *   when the state was kept or had no entry.
     */
    fun joinedLibrary(keyId: String): String? =
        choices.transactionWithResult {
            val state = syncState()
            when {
                state.library == keyId -> {
                    null
                }

                state.library == null && state.stream.isNotEmpty() -> {
                    choices.setLibrary(keyId)
                    null
                }

                else -> {
                    choices.startStream("")
                    choices.setLibrary(keyId)
                    state.device_file
                }
            }
        }

    /** This device's operations not published yet, with the log position each is at, oldest first. */
    fun unpublished(): List<Pair<Long, LoggedOp>> =
        choices.unpublished(syncState().published).executeAsList().map {
            it.row to LoggedOp(it.id, it.at, it.n, it.origin, it.subject, it.field_, it.item, it.value_)
        }

    /** Batches up to [nextSeq] are published, covering the log up to position [upTo]. */
    fun published(nextSeq: Long, upTo: Long) = choices.published(nextSeq, upTo)

    fun setSyncPageToken(token: String) = choices.setPageToken(token)

    /** Snapshot [gen] covers this device's batches before [seq]. */
    fun snapshotted(gen: Long, seq: Long) = choices.snapshotted(gen, seq)

    fun setSyncDeviceFile(id: String?) = choices.setDeviceFile(id)

    /** This device's files of the layout before the pipeline (its 8 MiB packs, its plain entry) are being deleted. */
    fun legacyGone() = choices.legacyGone()

    /** When a sync last finished here; null before the first, or after the user cleared it. */
    var lastSynced: Instant?
        get() = syncState().last_synced?.let(Instant::ofEpochMilli)
        set(at) {
            choices.setLastSynced(at?.toEpochMilli())
        }

    /** Every key's winning operation, tombstones included, and each album's first. */
    fun snapshotOps(): List<LoggedOp> =
        choices.snapshotOps().executeAsList().map {
            LoggedOp(it.id, it.at, it.n, it.origin, it.subject, it.field_, it.item, it.value_)
        }

    /**
     * Makes the choices what [target] (a copy's winning operations) says, by writing new
     * operations: nothing is undone in the log, so the revert syncs like any change and can
     * itself be reverted. A choice [target] doesn't hold (made after the copy) is cleared: a
     * mark taken off, an album or album item removed; names and covers of such albums stay
     * as they are, unseen while the album is gone. Returns the operations written.
     */
    fun revertTo(target: List<LoggedOp>): Int =
        synchronized(lock) {
            fun winners(ops: List<LoggedOp>) =
                ops
                    .filter { it.field in FIELDS }
                    .groupBy { Triple(it.subject, it.field, it.item) }
                    .mapValues { (_, same) -> same.maxWith(compareBy({ it.at }, { it.n }, { it.id })) }
            val want = winners(target)
            val now =
                winners(
                    choices.allOps().executeAsList().map {
                        LoggedOp(it.id, it.at, it.n, it.origin, it.subject, it.field_, it.item, it.value_)
                    },
                )
            val ops =
                want.filter { (key, op) -> now[key]?.value != op.value }.map { (key, op) ->
                    Op(key.first, key.second, key.third, op.value)
                } +
                    now
                        .filter { (key, op) -> key !in want && key.second in SWITCHED && op.value == ON }
                        .map { (key, _) -> Op(key.first, key.second, key.third, OFF) }
            write(ops, copy = ::copyAll)
            ops.size
        }

    /** Folds the whole log into the tables of current state again: what each write keeps. */
    fun refold() =
        synchronized(lock) {
            val generation =
                user.transactionWithResult {
                    fold(choices.keys().executeAsList().map { it.subject to it.field_ })
                    choices.bumpGeneration()
                    choices.generation().executeAsOne()
                }
            catalog.transaction {
                copyAll()
                mirror.setGeneration(generation)
            }
        }

    private fun albumWrite(id: String, ops: List<Op>): AlbumResult =
        synchronized(lock) {
            if (choices.album(id).executeAsOneOrNull() == null) return AlbumResult.NotFound
            write(ops, copy = { copyAlbum(id) })
            AlbumResult.Done
        }

    /**
     * Logs [ops] and folds the keys they touch, in one `user.db` transaction, then copies to
     * the catalog. [synced] ops are marked received in the same transaction.
     */
    private fun write(ops: List<Op>, copy: () -> Unit, synced: Boolean = false) =
        synchronized(lock) {
            if (ops.isEmpty()) return@synchronized
            val generation =
                user.transactionWithResult {
                    val stamp = Stamp(choices.clock().executeAsOne())
                    for (op in ops) {
                        // An operation from elsewhere keeps its own time under its ID, so every
                        // replica ranks it alike; this phone's clock moves past it, so a change
                        // made here afterwards still wins, even over one stamped by a clock ahead.
                        val (at, n) = op.at?.let { stamp.receive(it, op.n) } ?: stamp.tick(clock.millis())
                        choices.putOp(
                            Choice_op(
                                id = op.id ?: UUID.randomUUID().toString(),
                                at = at,
                                n = n,
                                origin = op.origin ?: stamp.origin,
                                subject = op.subject,
                                field_ = op.field,
                                item = op.obj,
                                value_ = op.value,
                            ),
                        )
                    }
                    stamp.save()
                    if (synced) ops.forEach { op -> op.id?.let(choices::markReceived) }
                    fold(ops.map { it.subject to it.field })
                    choices.bumpGeneration()
                    choices.generation().executeAsOne()
                }
            catalog.transaction {
                copy()
                mirror.setGeneration(generation)
            }
        }

    /**
     * The hybrid logical clock: a local operation is stamped after every one seen, even
     * when the wall clock went back or an import carried a time ahead of it.
     */
    private inner class Stamp(row: Choice_clock) {
        private var at = row.at
        private var n = row.n
        val origin: String = row.origin.ifEmpty { newOrigin() }

        fun tick(now: Long): Pair<Long, Long> {
            if (now > at) {
                at = now
                n = 0
            } else {
                n++
            }
            return at to n
        }

        fun receive(time: Long, counter: Long): Pair<Long, Long> {
            if (time > at || (time == at && counter > n)) {
                at = time
                n = counter
            }
            return time to counter
        }

        fun save() = choices.setClock(at, n, origin)
    }

    /** Folds the keys touched, each mark once and each album once; unknown fields stay unfolded. */
    private fun fold(keys: List<Pair<String, String>>) {
        keys.filter { it.second in MARK_FIELDS }.toSet().forEach { (subject, field) -> foldMark(subject, field) }
        keys
            .filter { it.second in FIELDS && it.second !in MARK_FIELDS }
            .map { it.first }
            .toSet()
            .forEach(::foldAlbum)
    }

    private fun foldMark(fingerprint: String, kind: String) {
        val won = choices.winner(fingerprint, kind, "").executeAsOneOrNull()
        if (won?.value_ == ON) choices.setMark(fingerprint, kind, won.at) else choices.removeMark(fingerprint, kind)
    }

    private fun foldAlbum(id: String) {
        choices.removeItemsOf(id)
        if (choices.winner(id, ALBUM, "").executeAsOneOrNull()?.value_ != ON) {
            choices.deleteAlbum(id)
            return
        }
        val span = choices.albumSpan(id).executeAsOne()
        choices.putAlbum(
            Album(
                id = id,
                name = choices.winner(id, NAME, "").executeAsOneOrNull()?.value_ ?: UNNAMED,
                cover = choices.winner(id, COVER, "").executeAsOneOrNull()?.value_,
                created_at = span.first ?: 0,
                updated_at = span.last ?: 0,
            ),
        )
        // The row was replaced, which drops its items: write the winners back.
        choices.removeItemsOf(id)
        choices.itemWinners(id).executeAsList().filter { it.value_ == ON }.forEach {
            choices.setAlbumItem(id, it.item, it.at)
        }
    }

    private fun refill() {
        val generation = choices.generation().executeAsOne()
        catalog.transaction {
            copyAll()
            mirror.setGeneration(generation)
        }
    }

    private fun copyAll() {
        mirror.clearMarks()
        mirror.clearAlbums()
        mirror.clearAlbumItems()
        choices.marks().executeAsList().forEach { mirror.putMark(it.fingerprint, it.kind) }
        choices.albums().executeAsList().forEach { mirror.putAlbum(it.toMirror()) }
        choices.albumItems().executeAsList().forEach {
            mirror.putAlbumItem(User_album_item(it.album_id, it.fingerprint))
        }
    }

    private fun copyAlbum(id: String) {
        mirror.removeAlbum(id)
        mirror.removeItemsOfAlbum(id)
        choices.album(id).executeAsOneOrNull()?.let { mirror.putAlbum(it.toMirror()) } ?: return
        choices.itemsOfAlbum(id).executeAsList().forEach {
            mirror.putAlbumItem(User_album_item(it.album_id, it.fingerprint))
        }
    }

    private fun Album.toMirror() = User_album(id, name, cover, updated_at)

    private companion object {
        /** Stays well under SQLite's bound-parameter limit. */
        const val CHUNK = 500
        const val ON = "1"
        const val OFF = "0"
        const val ALBUM = "album"
        const val NAME = "name"
        const val COVER = "cover"
        const val ITEM = "item"

        /** This phone's clean-up; never exported. */
        const val LOCAL = "local"
        val SWITCH = setOf(ON, OFF)

        const val UNNAMED = "Album"
        val MARK_FIELDS = Mark.entries.map { it.dbValue }.toSet()
        val FIELDS = MARK_FIELDS + setOf(ALBUM, NAME, COVER, ITEM)

        /** Fields that are on or off: what a revert clears when the copy doesn't hold them. */
        val SWITCHED = MARK_FIELDS + setOf(ALBUM, ITEM)

        fun carried(from: Fingerprint, to: Fingerprint, what: String) = "carry:${from.hex}:${to.hex}:$what"
    }
}
