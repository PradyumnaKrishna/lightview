// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.user

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.db.User_album
import `in`.onpy.lightview.engine.catalog.db.User_album_item
import `in`.onpy.lightview.engine.user.db.Album
import `in`.onpy.lightview.engine.user.db.Choice_clock
import `in`.onpy.lightview.engine.user.db.Choice_held
import `in`.onpy.lightview.engine.user.db.Choice_op
import `in`.onpy.lightview.engine.user.db.Library_folder
import `in`.onpy.lightview.engine.user.db.Person
import `in`.onpy.lightview.engine.user.db.Person_face
import `in`.onpy.lightview.engine.user.db.Sync_state
import `in`.onpy.lightview.engine.user.db.UserDatabase
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Clock
import java.time.Duration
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

/** [cryptCheck] tells whether a crypt config opens the folder; [shown] is this device's own choice. */
data class LibraryFolder(
    val key: String,
    val kind: String,
    val name: String,
    val cryptCheck: String?,
    val shown: Boolean,
) {
    val root: String get() = key.substringAfter(':')
}

/** `drive:<Drive folder ID>`, alike whether the folder is read plain or through crypt. */
fun folderKey(kind: String, root: String): String = "${kind.substringBefore('-')}:$root"

/** Wall time [at] (epoch ms) and a counter [n] within it. */
data class ClockTime(val at: Long, val n: Long)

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
    private val personRows = user.peopleQueries
    private val mirror = catalog.userMirrorQueries
    private val lock = Any()
    private val peopleChanged = MutableStateFlow(0L)

    val people = PersonChoices(this, personRows)

    /**
     * Counts up after every write that touched a choice about people, here or merged from
     * elsewhere (and after a refold), so `ml/People` regroups; its first value is no change.
     */
    val peopleChanges: StateFlow<Long> = peopleChanged.asStateFlow()

    /**
     * One operation: [field] of [subject] (and [obj] for an album's item) set to [value].
     * [id] and [at] are given for operations from elsewhere (an import, a carried choice),
     * so the same operation always has the same ID; local ones get both here, but a
     * revert's, dated when the user asked ([revertTo]).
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

    /** Run once when the engine opens, before anything reads either database. */
    fun syncMirror(): MirrorSync =
        synchronized(lock) {
            val refolded = foldNewFields()
            if (!refolded && mirror.generation().executeAsOne() == choices.generation().executeAsOne()) {
                return MirrorSync.Unchanged
            }
            refill()
            MirrorSync.Refilled
        }

    /** Folding is pure, so refolding the whole log ignores the order operations arrived in. */
    private fun foldNewFields(): Boolean {
        if (choices.foldedWith().executeAsOne() >= FOLD_VERSION) return false
        user.transaction {
            fold(choices.keys().executeAsList().map { it.subject to it.field_ })
            choices.setFoldedWith(FOLD_VERSION)
            choices.bumpGeneration()
        }
        return true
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
     * Clean-up on this phone, not the user's choice: its operations are never exported, so another phone
     * that still has the file keeps its choices. Nothing is cleared while a library folder is hidden here,
     * as a copy may sit there, out of the catalog.
     */
    fun releaseUnreferenced(fingerprints: Collection<Fingerprint>): Int =
        synchronized(lock) {
            val hexes = fingerprints.map { it.hex }.toSet()
            if (hexes.isEmpty() || hidesFolders()) return@synchronized 0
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

    /**
     * Oldest first, without this phone's clean-up. Without [cryptChecks], crypt checks are left out: a check
     * lets whoever holds it test rclone passwords offline.
     */
    fun log(cryptChecks: Boolean = true): List<LoggedOp> =
        choices
            .allOps()
            .executeAsList()
            .filter {
                it.origin != LOCAL && (cryptChecks || it.field_ != CRYPT_CHECK)
            }.map {
                LoggedOp(it.id, it.at, it.n, it.origin, it.subject, it.field_, it.item, it.value_)
            }

    data class FileCounts(val marks: Int, val albums: Int)

    fun describe(ops: List<LoggedOp>): FileCounts =
        FileCounts(
            marks = ops.filter { it.field in MARK_FIELDS }.distinctBy { it.subject }.size,
            albums = ops.filter { it.field == NAME }.distinctBy { it.subject }.size,
        )

    /**
     * Operations on unknown fields are kept unfolded, so a newer version's choices survive a round trip.
     * One dated more than [AHEAD] ahead is held back until its time is near ([releaseHeld]), so a clock far
     * ahead or a forged file can't win every key for years, nor drag this phone's clock with it.
     *
     * @param synced came through Drive sync, so this device never publishes them again.
     */
    fun mergeLog(ops: List<LoggedOp>, synced: Boolean = false): MergeReport {
        releaseHeld()
        val (valid, malformed) = ops.partition { it.field !in FIELDS || it.isWellFormed() }
        val until = clock.millis() + AHEAD.toMillis()
        val (due, ahead) = valid.partition { it.at <= until }
        if (ahead.isNotEmpty()) hold(ahead, synced)
        return mergeValid(due, synced).copy(skipped = malformed.size)
    }

    fun releaseHeld(): Int {
        val due = choices.heldUntil(clock.millis() + AHEAD.toMillis()).executeAsList()
        if (due.isEmpty()) return 0
        due.groupBy { it.synced != 0L }.forEach { (synced, held) ->
            mergeValid(
                held.map { LoggedOp(it.id, it.at, it.n, it.origin, it.subject, it.field_, it.item, it.value_) },
                synced,
            )
        }
        due.map { it.id }.chunked(CHUNK).forEach(choices::released)
        return due.size
    }

    private fun hold(ops: List<LoggedOp>, synced: Boolean) =
        user.transaction {
            ops.forEach {
                choices.hold(
                    Choice_held(
                        it.id,
                        it.at,
                        it.n,
                        it.origin,
                        it.subject,
                        it.field,
                        it.item,
                        it.value,
                        if (synced) 1 else 0,
                    ),
                )
            }
        }

    /** Merges well-formed operations [valid] now. */
    private fun mergeValid(valid: List<LoggedOp>, synced: Boolean): MergeReport =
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
                .filter { it.field in CHOICE_FIELDS }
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

    private fun LoggedOp.isWellFormed(): Boolean =
        when (field) {
            in MARK_FIELDS -> {
                Fingerprint.isValid(subject) && item.isEmpty() && value in SWITCH
            }

            ALBUM -> {
                item.isEmpty() && value in SWITCH
            }

            NAME -> {
                item.isEmpty() && value != null && AlbumName.parse(value) != null
            }

            COVER -> {
                item.isEmpty() && (value == null || Fingerprint.isValid(value))
            }

            ITEM -> {
                Fingerprint.isValid(item) && value in SWITCH
            }

            FOLDER -> {
                ':' in subject && item.isEmpty() && value?.isEmpty() != true
            }

            FOLDER_NAME -> {
                item.isEmpty() && value != null && AlbumName.parse(value)?.value == value
            }

            MOVED_TO -> {
                ':' in subject && item.isEmpty() && value != null && ':' in value && value != subject
            }

            CRYPT_CHECK -> {
                item.isEmpty() && (value == null || value.matches(CHECK))
            }

            EXCLUDED -> {
                item.isNotEmpty() && value in SWITCH
            }

            PERSON, PERSON_HIDDEN -> {
                isPersonId(subject) && item.isEmpty() && value in SWITCH
            }

            PERSON_NAME -> {
                isPersonId(subject) && item.isEmpty() &&
                    (value == null || AlbumName.parse(value)?.value == value)
            }

            PERSON_COVER -> {
                isPersonId(subject) && item.isEmpty() && (value == null || FaceKey.parse(value) != null)
            }

            PERSON_FACE -> {
                isPersonId(subject) && FaceKey.parse(item) != null && (value == null || value in SWITCH)
            }

            MERGED_INTO -> {
                isPersonId(subject) && item.isEmpty() &&
                    (value == null || (isPersonId(value) && value != subject))
            }

            FACE_IGNORED -> {
                Fingerprint.isValid(subject) && FaceBox.parse(item) != null && value in SWITCH
            }

            else -> {
                false
            }
        }

    private fun isPersonId(id: String) = UUID_TEXT.matches(id)

    /**
     * Counts gains on the choices, not the log, which may grow while nothing changes. Only the keys [ops]
     * touch are counted and copied: a joining device merges many batches, each would refill everything.
     */
    private fun merged(ops: List<Op>, fingerprints: List<String>, synced: Boolean): MergeReport =
        synchronized(lock) {
            val keys = ops.map { it.subject to it.field }
            val before = touchedState(keys)
            write(ops, copy = { copyKeys(keys) }, synced = synced)
            val after = touchedState(keys)
            val matched =
                fingerprints.chunked(CHUNK).sumOf {
                    catalog.assetMetadataQueries
                        .referencedFingerprints(it)
                        .executeAsList()
                        .size
                }
            MergeReport(
                marksAdded = (after.marks - before.marks).size,
                albumsAdded = (after.albums - before.albums).size,
                albumItemsAdded = (after.albumItems - before.albumItems).size,
                matched = matched,
                waiting = fingerprints.size - matched,
            )
        }

    private data class Touched(
        val marks: Set<Pair<String, String>>,
        val albums: Set<String>,
        val albumItems: Set<Pair<String, String>>,
    )

    private fun touchedState(keys: List<Pair<String, String>>): Touched {
        val marked = keys.filter { it.second in MARK_FIELDS }.toSet()
        val albums = keys.filter { it.second in ALBUM_FIELDS }.mapTo(mutableSetOf()) { it.first }
        val present = albums.filterTo(mutableSetOf()) { choices.album(it).executeAsOneOrNull() != null }
        return Touched(
            marks =
                marked
                    .map { it.first }
                    .distinct()
                    .chunked(CHUNK)
                    .flatMap { choices.marksFor(it).executeAsList() }
                    .map { it.fingerprint to it.kind }
                    .filterTo(mutableSetOf()) { it in marked },
            albums = present,
            albumItems =
                present.flatMapTo(mutableSetOf()) { id ->
                    choices.itemsOfAlbum(id).executeAsList().map { id to it.fingerprint }
                },
        )
    }

    private fun copyKeys(keys: List<Pair<String, String>>) {
        copyChoicesOf(
            keys.filter { it.second in MARK_FIELDS }.map { it.first }.distinct(),
            keys.filter { it.second in ALBUM_FIELDS }.map { it.first },
        )
        if (keys.any { it.second in FOLDER_FIELDS }) copyFolders()
    }

    // Drive sync's view of the log (ChoiceSync); its state lives in user.db beside the log.

    /** Where Drive sync is up to. */
    fun syncState(): Sync_state = choices.syncState().executeAsOne()

    /** Starts this device's stream of batches as [stream]: nothing published, everything read again. */
    fun startSyncStream(stream: String) = choices.startStream(stream)

    /**
     * Ties the sync state to library [libraryId]. Joining another library than the one the
     * state was built against starts afresh, since what it says was published, read or
     * already in Drive was about the other library's folder.
     *
     * @return the Drive file of this device's entry in the state started afresh, for the
     *   caller to delete so the library's devices don't list one that no longer syncs; null
     *   when the state was kept or had no entry.
     */
    fun joinedLibrary(libraryId: String): String? =
        choices.transactionWithResult {
            val state = syncState()
            if (state.library == libraryId) return@transactionWithResult null
            choices.startStream("")
            choices.setLibrary(libraryId)
            state.entry_file
        }

    /** This device's operations not published yet, with the log position each is at, oldest first. */
    fun unpublished(): List<Pair<Long, LoggedOp>> =
        choices.unpublished(syncState().published).executeAsList().map {
            it.row to LoggedOp(it.id, it.at, it.n, it.origin, it.subject, it.field_, it.item, it.value_)
        }

    /** Batches up to [nextSeq] are published, covering the log up to position [upTo]. */
    fun published(nextSeq: Long, upTo: Long) = choices.published(nextSeq, upTo)

    fun setSyncPageToken(token: String) = choices.setPageToken(token)

    /** This device's batches before [seq] are deleted, as a copy covers them. */
    fun batchesGoneBefore(seq: Long) = choices.batchesGoneBefore(seq)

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

    /** After every operation logged or seen here and before any logged later, so a revert runs as of the tap. */
    fun clockNow(): ClockTime =
        synchronized(lock) {
            user.transactionWithResult {
                val stamp = Stamp(choices.clock().executeAsOne())
                val (at, n) = stamp.tick(clock.millis())
                stamp.save()
                ClockTime(at, n)
            }
        }

    /**
     * Writes new operations dated [asOf] instead of undoing the log, so a revert syncs, can be reverted, and
     * loses to later changes anywhere; repeating it writes nothing. Folders stay; a choice [target] lacks is
     * cleared, but the names and covers of albums it removes stay, unseen.
     */
    fun revertTo(target: List<LoggedOp>, asOf: ClockTime): Int =
        synchronized(lock) {
            // The folder list is left as it is: a revert is about marks, albums and people.
            fun winners(ops: List<LoggedOp>) =
                ops
                    .filter { it.field in CHOICE_FIELDS || it.field in PERSON_FIELDS }
                    .groupBy { Triple(it.subject, it.field, it.item) }
                    .mapValues { (_, same) -> same.maxWith(compareBy({ it.at }, { it.n }, { it.id })) }
            val want = winners(target)
            val now =
                winners(
                    choices
                        .allOps()
                        .executeAsList()
                        .filter { it.at < asOf.at || (it.at == asOf.at && it.n <= asOf.n) }
                        .map { LoggedOp(it.id, it.at, it.n, it.origin, it.subject, it.field_, it.item, it.value_) },
                )
            val ops =
                want.filter { (key, op) -> now[key]?.value != op.value }.map { (key, op) ->
                    Op(key.first, key.second, key.third, op.value, at = asOf.at, n = asOf.n)
                } +
                    now
                        .filter { (key, op) -> key !in want && key.second in SWITCHED && op.value == ON }
                        .map { (key, _) -> Op(key.first, key.second, key.third, OFF, at = asOf.at, n = asOf.n) } +
                    // A face confirmed or rejected after the copy goes back to no choice.
                    now
                        .filter { (key, op) -> key !in want && key.second == PERSON_FACE && op.value != null }
                        .map { (key, _) -> Op(key.first, key.second, key.third, null, at = asOf.at, n = asOf.n) }
            write(ops, copy = { copyKeys(ops.map { it.subject to it.field }) })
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
            peopleChanged.value++
        }

    private fun albumWrite(id: String, ops: List<Op>): AlbumResult =
        synchronized(lock) {
            if (choices.album(id).executeAsOneOrNull() == null) return AlbumResult.NotFound
            write(ops, copy = { copyAlbum(id) })
            AlbumResult.Done
        }

    /** [local] changes this device's unlogged state in the same `user.db` transaction, before the fold. */
    private fun write(ops: List<Op>, copy: () -> Unit, synced: Boolean = false, local: (() -> Unit)? = null) =
        synchronized(lock) {
            if (ops.isEmpty() && local == null) return@synchronized
            val generation =
                user.transactionWithResult {
                    local?.invoke()
                    log(ops, synced)
                    choices.bumpGeneration()
                    choices.generation().executeAsOne()
                }
            catalog.transaction {
                copy()
                mirror.setGeneration(generation)
            }
            if (ops.any { it.field in PERSON_FIELDS }) peopleChanged.value++
        }

    /** One change to a choice, for [PersonChoices]: [field] of [subject] (and [item]) set to [value]. */
    internal data class Change(
        val subject: String,
        val field: String,
        val item: String = "",
        val value: String?,
        /** The operation's ID, when the caller must know it later ([winningId]); a new one otherwise. */
        val id: String? = null,
    )

    /** Logs [changes] as the user's, now, and folds them. */
    internal fun writeChoices(changes: List<Change>) =
        write(changes.map { Op(it.subject, it.field, it.item, it.value, id = it.id) }, copy = {})

    /** The winning value of one key; null also when the log holds no operation on it. */
    internal fun winning(subject: String, field: String, item: String = ""): String? =
        choices.winner(subject, field, item).executeAsOneOrNull()?.value_

    /** The ID of one key's winning operation; null when the log holds none. */
    internal fun winningId(subject: String, field: String, item: String = ""): String? =
        choices.winner(subject, field, item).executeAsOneOrNull()?.id

    /** For a read and the writes it decides, with no other write in between. */
    internal fun <T> locked(block: () -> T): T = synchronized(lock, block)

    /** Must run inside a `user.db` transaction. */
    private fun log(ops: List<Op>, synced: Boolean) {
        if (ops.isEmpty()) return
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

    /** Unknown fields stay unfolded, for a newer build to fold. */
    private fun fold(keys: List<Pair<String, String>>) {
        keys.filter { it.second in MARK_FIELDS }.toSet().forEach { (subject, field) -> foldMark(subject, field) }
        keys
            .filter { it.second in ALBUM_FIELDS }
            .map { it.first }
            .toSet()
            .forEach(::foldAlbum)
        keys
            .filter { it.second in FOLDER_FIELDS }
            .map { it.first }
            .toSet()
            .forEach(::foldFolder)
        keys
            .filter { it.second in PERSON_FIELDS && it.second != FACE_IGNORED }
            .map { it.first }
            .toSet()
            .forEach(::foldPerson)
        keys
            .filter { it.second == FACE_IGNORED }
            .map { it.first }
            .toSet()
            .forEach(::foldIgnored)
    }

    /**
     * A person's row, faces and merge as its winning operations have them. A person merged or
     * removed has no row; its confirmed and rejected faces stay, for `ml/People` to carry to
     * where it was merged.
     */
    private fun foldPerson(id: String) {
        // Operations a build that didn't know these fields kept were never checked: one that
        // isn't well formed counts as none, here as when merged.
        fun won(field: String) =
            choices
                .winner(id, field, "")
                .executeAsOneOrNull()
                ?.takeIf { it.toLogged().isWellFormed() }
                ?.value_
        if (won(PERSON) == ON) {
            personRows.putPerson(
                Person(
                    id,
                    won(PERSON_NAME),
                    if (won(PERSON_HIDDEN) ==
                        ON
                    ) {
                        1
                    } else {
                        0
                    },
                    won(PERSON_COVER),
                ),
            )
        } else {
            personRows.removePerson(id)
        }
        val into = won(MERGED_INTO)
        if (into != null) personRows.setMerged(id, into) else personRows.clearMerged(id)
        personRows.clearFacesOf(id)
        personRows.itemWinnersOf(id, PERSON_FACE).executeAsList().filter { it.toLogged().isWellFormed() }.forEach {
            it.value_?.let { v ->
                personRows.putPersonFace(
                    Person_face(
                        id,
                        it.item,
                        if (v ==
                            ON
                        ) {
                            1
                        } else {
                            0
                        },
                        it.at,
                        it.n,
                        it.id,
                    ),
                )
            }
        }
    }

    private fun Choice_op.toLogged() = LoggedOp(id, at, n, origin, subject, field_, item, value_)

    private fun foldIgnored(fingerprint: String) {
        personRows.clearIgnoredOf(fingerprint)
        personRows
            .itemWinnersOf(fingerprint, FACE_IGNORED)
            .executeAsList()
            .filter {
                it.value_ == ON && it.toLogged().isWellFormed()
            }.forEach {
                personRows.setIgnored(fingerprint, it.item)
            }
    }

    /** A removed folder loses its row; its operations and this device's choices about it stay for [folded]. */
    private fun foldFolder(key: String) {
        val kind = choices.winner(key, FOLDER, "").executeAsOneOrNull()?.value_
        if (kind == null) {
            choices.removeLibraryFolder(key)
            return
        }
        choices.putLibraryFolder(
            Library_folder(
                folder = key,
                kind = kind,
                name = choices.winner(key, FOLDER_NAME, "").executeAsOneOrNull()?.value_ ?: key.substringAfter(':'),
                crypt_check = choices.winner(key, CRYPT_CHECK, "").executeAsOneOrNull()?.value_,
            ),
        )
        choices.clearExcluded(key)
        choices.exclusionWinners(key).executeAsList().filter { it.value_ == ON }.forEach {
            choices.putExcluded(key, it.item)
        }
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
        copyFolders()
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

    // The folder list, names, crypt checks and everywhere-exclusions are operations, so they sync and
    // survive a catalog rebuild; what this device shows or hides inside stays here. library_source is a copy.

    fun folded(): FolderFold {
        val excluded = choices.excluded().executeAsList().groupBy({ it.folder }, { it.dir })
        return FolderFold(
            library =
                choices.libraryFolders().executeAsList().associate {
                    it.folder to LibraryFolder(it.folder, it.kind, it.name, it.crypt_check, shown = false)
                },
            excluded = excluded.mapValues { it.value.toSet() },
            removed =
                choices
                    .fieldWinners(FOLDER)
                    .executeAsList()
                    .filter { it.value_ == null }
                    .mapTo(mutableSetOf()) { it.subject },
            movedTo =
                choices
                    .fieldWinners(MOVED_TO)
                    .executeAsList()
                    .mapNotNull { w ->
                        w.value_?.let { w.subject to it }
                    }.toMap(),
            choices = choices.shownChoices().executeAsList().associate { it.folder to (it.shown != 0L) },
            skipped =
                choices
                    .skippedHere()
                    .executeAsList()
                    .groupBy(
                        { it.folder },
                        { it.path },
                    ).mapValues { it.value.toSet() },
        )
    }

    /** A hidden folder's files aren't in the catalog, so kept data and choices are freed only while false. */
    fun hidesFolders(): Boolean = folded().let { fold -> fold.library.keys.any { it !in fold.shown } }

    fun libraryFolders(): List<LibraryFolder> = folded().folders.sortedBy { it.name }

    /** Also shows the folder here; one already in the library keeps its name. */
    fun addFolder(kind: String, root: String, name: String, cryptCheck: String?) =
        synchronized(lock) {
            val key = folderKey(kind, root)
            val now = choices.libraryFolder(key).executeAsOneOrNull()
            val ops =
                listOfNotNull(
                    Op(key, FOLDER, value = kind).takeIf { now?.kind != kind },
                    Op(key, FOLDER_NAME, value = folderName(name, root)).takeIf { now == null },
                    cryptCheck?.let { Op(key, CRYPT_CHECK, value = it) }?.takeIf { now?.crypt_check != cryptCheck },
                )
            write(ops, copy = ::copyFolders, local = { choices.show(key) })
        }

    /** False when [key] is not in the library, as for every folder write. */
    fun renameFolder(key: String, name: AlbumName): Boolean =
        folderWrite(key) { listOf(Op(key, FOLDER_NAME, value = name.value)) }

    /** [fromLibrary] also removes it from the library, so no device shows it; choices and backed-up data stay. */
    fun removeFolder(key: String, fromLibrary: Boolean): Boolean =
        synchronized(lock) {
            if (choices.libraryFolder(key).executeAsOneOrNull() == null) return@synchronized false
            write(
                listOfNotNull(Op(key, FOLDER, value = null).takeIf { fromLibrary }),
                copy = ::copyFolders,
                local = { choices.unshow(key) },
            )
            true
        }

    fun showFolder(key: String): Boolean =
        synchronized(lock) {
            if (choices.libraryFolder(key).executeAsOneOrNull() == null) return@synchronized false
            write(emptyList(), copy = ::copyFolders, local = { choices.show(key) })
            true
        }

    fun setCryptCheck(key: String, check: String) {
        folderWrite(key) { listOf(Op(key, CRYPT_CHECK, value = check)) }
    }

    /** Only files directly in [dir]; folders inside it keep their own choice. */
    fun excludeEverywhere(key: String, dir: String, excluded: Boolean): Boolean =
        folderWrite(key) { listOf(Op(key, EXCLUDED, dir, if (excluded) ON else OFF)) }

    /**
     * [path] is below the root, as walks name it; folders inside keep their own choice. Showing also clears
     * the choice in the places [key] moved from.
     */
    fun skipHere(key: String, path: String, skipped: Boolean) {
        require(path.isNotEmpty()) { "The library folder itself can't be skipped" }
        write(
            emptyList(),
            copy = ::copyFolders,
            local = {
                if (skipped) {
                    choices.skipHere(key, path)
                } else {
                    (listOf(key) + folded().earlierPlacesOf(key)).forEach { choices.unskipHere(it, path) }
                }
            },
        )
    }

    /**
     * Records the move ([MOVED_TO]) so every device that showed [from] shows the new place with what it hid
     * there, and its catalog folder keeps its files for the next walk to match.
     */
    fun reconnectFolder(from: String, kind: String, root: String, cryptCheck: String?) =
        synchronized(lock) {
            val old = choices.libraryFolder(from).executeAsOneOrNull() ?: return@synchronized
            val key = folderKey(kind, root)
            val moved = key != from
            val excluded =
                if (moved) choices.exclusionWinners(from).executeAsList().filter { it.value_ == ON } else emptyList()
            val ops =
                listOfNotNull(
                    Op(from, FOLDER, value = null).takeIf { moved },
                    Op(from, MOVED_TO, value = key).takeIf { moved },
                    Op(key, FOLDER, value = kind),
                    Op(key, FOLDER_NAME, value = old.name),
                    cryptCheck?.let { Op(key, CRYPT_CHECK, value = it) },
                ) + excluded.map { Op(key, EXCLUDED, it.item, ON) }
            write(ops, copy = ::copyFolders)
        }

    private fun folderWrite(key: String, ops: () -> List<Op>): Boolean =
        synchronized(lock) {
            if (choices.libraryFolder(key).executeAsOneOrNull() == null) return@synchronized false
            write(ops(), copy = ::copyFolders)
            true
        }

    /**
     * Projects the folded folders ([folded]) onto the catalog: its folders become the ones
     * shown here, with their names, kinds and hidden folders. A catalog folder the fold says
     * is not shown here goes, with its files, unless it moved to a place shown here, which
     * then keeps its files to be matched by the next walk. "Not shown" only ever comes from
     * an operation (taken out of the library, moved) or the user's choice
     * here, never from something missing. A folder the log has never named stays (no
     * decision is known about it). Idempotent: running it again changes nothing.
     */
    private fun copyFolders() {
        val folders = catalog.librarySourceQueries
        val fold = folded()
        val rows = folders.all().executeAsList().associateByTo(mutableMapOf()) { folderKey(it.kind, it.root) }
        for ((key, row) in rows.toMap()) {
            if (key in fold.shown || (key !in fold.library && key !in fold.removed)) continue
            val to = fold.placeOf(key)?.takeIf { key in fold.removed && it in fold.shown && it !in rows }
            if (to != null) {
                val kind = fold.library.getValue(to).kind
                folders.reconnect(kind, to.substringAfter(':'), row.id)
                rows.remove(key)
                rows[to] = row.copy(kind = kind, root = to.substringAfter(':'))
            } else {
                folders.deleteAssetsOf(row.id)
                folders.delete(row.id)
            }
        }
        for (key in fold.shown) {
            val folder = fold.library.getValue(key)
            val row = rows[key]
            val id =
                if (row == null) {
                    folders.insert(folder.kind, key.substringAfter(':'), folder.name)
                    folders.lastInsertedId().executeAsOne()
                } else {
                    if (row.kind != folder.kind || row.display_name != folder.name) {
                        folders.update(folder.kind, folder.name, row.id)
                    }
                    row.id
                }
            folders.clearSkipped(id)
            fold.skippedIn(key).forEach { folders.skip(id, it) }
            folders.clearExcluded(id)
            fold.excluded[key].orEmpty().forEach { folders.exclude(id, it) }
        }
    }

    private fun folderName(raw: String, root: String): String =
        raw
            .trim()
            .take(AlbumName.MAX_LENGTH)
            .trim()
            .ifEmpty { root.take(AlbumName.MAX_LENGTH) }

    internal companion object {
        /** Stays well under SQLite's bound-parameter limit. */
        const val CHUNK = 500

        /**
         * What this build folds, as a number raised whenever [FIELDS] grows or the fold
         * changes: a log last folded with a lower one is folded again ([foldNewFields]). 1: marks,
         * albums and the library's folders; 2: folders moved ([MOVED_TO]); 3: the fold no
         * longer writes this device's choices ([FolderFold]); 4: people ([PERSON_FIELDS]).
         */
        const val FOLD_VERSION = 4L

        val AHEAD: Duration = Duration.ofDays(1)
        const val ON = "1"
        const val OFF = "0"
        const val ALBUM = "album"
        const val NAME = "name"
        const val COVER = "cover"
        const val ITEM = "item"
        const val FOLDER = "folder"
        const val FOLDER_NAME = "folderName"
        const val CRYPT_CHECK = "cryptCheck"
        const val EXCLUDED = "excluded"

        /** On a folder removed because it moved: the key of its new place. */
        const val MOVED_TO = "movedTo"

        // People (PersonChoices): a person by its UUID, and boxes that are not a face.
        const val PERSON = "person"
        const val PERSON_NAME = "personName"
        const val PERSON_HIDDEN = "personHidden"
        const val PERSON_COVER = "personCover"
        const val PERSON_FACE = "personFace"
        const val MERGED_INTO = "mergedInto"
        const val FACE_IGNORED = "faceIgnored"

        /** A person's ID: a UUID as `UUID.toString` writes it. */
        val UUID_TEXT = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

        val CHECK = Regex("[0-9a-f]{32}")

        /** This phone's clean-up; never exported. */
        const val LOCAL = "local"
        val SWITCH = setOf(ON, OFF)

        const val UNNAMED = "Album"
        val MARK_FIELDS = Mark.entries.map { it.dbValue }.toSet()
        val ALBUM_FIELDS = setOf(ALBUM, NAME, COVER, ITEM)
        val FOLDER_FIELDS = setOf(FOLDER, FOLDER_NAME, CRYPT_CHECK, EXCLUDED, MOVED_TO)
        val PERSON_FIELDS =
            setOf(PERSON, PERSON_NAME, PERSON_HIDDEN, PERSON_COVER, PERSON_FACE, MERGED_INTO, FACE_IGNORED)

        val CHOICE_FIELDS = MARK_FIELDS + ALBUM_FIELDS
        val FIELDS = CHOICE_FIELDS + FOLDER_FIELDS + PERSON_FIELDS

        /** Fields that are on or off: what a revert clears when the copy doesn't hold them. */
        val SWITCHED = MARK_FIELDS + setOf(ALBUM, ITEM, PERSON, PERSON_HIDDEN, FACE_IGNORED)

        fun carried(from: Fingerprint, to: Fingerprint, what: String) = "carry:${from.hex}:${to.hex}:$what"
    }
}
