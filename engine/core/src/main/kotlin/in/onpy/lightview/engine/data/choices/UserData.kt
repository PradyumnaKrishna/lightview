// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.data.choices

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.data.db.IN_CHUNK
import `in`.onpy.lightview.engine.data.identity.Fingerprint
import `in`.onpy.lightview.engine.user.db.Choice_clock
import `in`.onpy.lightview.engine.user.db.Choice_held
import `in`.onpy.lightview.engine.user.db.Choice_op
import `in`.onpy.lightview.engine.user.db.Library_folder
import `in`.onpy.lightview.engine.user.db.Problem_ignored
import `in`.onpy.lightview.engine.user.db.UserDatabase
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Clock
import java.time.Duration
import java.util.UUID

enum class Mark(val dbValue: String) {
    Favorite("favorite"),
    Archived("archived"),
    Hidden("hidden"),
}

/**
 * [changed] names only the items whose mark moved, so undoing touches exactly those. [unarchived]
 * is set when an item left the archive: the one change with kept data to bring back.
 */
data class ItemsChange(val changed: List<String>, val notReady: List<String>, val unarchived: Boolean = false)

data class MarkEntry(val fingerprint: Fingerprint, val mark: Mark, val markedAt: Long)

@JvmInline
value class DisplayName private constructor(val value: String) {
    companion object {
        const val MAX_LENGTH = 100

        fun parse(raw: String): DisplayName? =
            raw.trim().takeIf { it.isNotEmpty() && it.length <= MAX_LENGTH }?.let(::DisplayName)
    }
}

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

/** The phone's own photos: one folder, whose choices never leave the phone, as no other device can read it. */
const val KIND_PHONE = "phone"

val PHONE_KEY = folderKey(KIND_PHONE, "")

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

    /** Counts up after every write touching people's choices, here or merged, so `ml/People` regroups. */
    val peopleChanges: StateFlow<Long> = peopleChanged.asStateFlow()

    /**
     * [id] and [at] are null for local operations, which get both here. Ones from elsewhere keep theirs so an
     * operation has one ID everywhere, and an undoable change sets [id] to know it.
     */
    internal data class Op(
        val subject: String,
        val field: String,
        val item: String = "",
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

    fun mark(fingerprints: Set<Fingerprint>, mark: Mark, on: Boolean) {
        if (fingerprints.isEmpty()) return
        val hexes = fingerprints.map { it.hex }
        write(
            hexes.map { Op(it, mark.dbValue, value = if (on) ON else OFF) },
            copy = {
                hexes.chunked(IN_CHUNK).forEach { chunk ->
                    mirror.removeMarksFor(chunk)
                    choices.marksFor(chunk).executeAsList().forEach { mirror.putMark(it.fingerprint, it.kind) }
                }
            },
        )
    }

    /**
     * Marks catalog items. One still waiting for metadata has no [Fingerprint] to key the mark by
     * yet, so it comes back as not ready rather than failing the request.
     */
    fun setMark(assetIds: List<String>, mark: Mark, on: Boolean): ItemsChange {
        // The phone's own photos have no Archive: they go to Android's trash.
        val onPhone =
            if (mark == Mark.Archived && on) {
                assetIds.chunked(IN_CHUNK).flatMapTo(HashSet()) {
                    catalog.sourceObjectQueries
                        .phoneFilesOf(it)
                        .executeAsList()
                        .map { f -> f.asset_id }
                }
            } else {
                emptySet()
            }
        val found =
            assetIds
                .filterNot { it in onPhone }
                .distinct()
                .chunked(IN_CHUNK)
                .flatMap { catalog.assetMetadataQueries.fingerprintsOf(it).executeAsList() }
                .associate { it.asset_id to Fingerprint(it.fingerprint) }
        val fingerprints = found.values.toSet()
        val before = marked(fingerprints, mark)
        mark(fingerprints, mark, on)
        val moved = found.filterValues { (it in before) != on }.keys.toList()
        return ItemsChange(
            moved,
            assetIds.filterNot { it in found || it in onPhone },
            unarchived = mark == Mark.Archived && !on && moved.isNotEmpty(),
        )
    }

    fun marked(fingerprints: Set<Fingerprint>, mark: Mark): Set<Fingerprint> =
        fingerprints
            .map { it.hex }
            .chunked(IN_CHUNK)
            .flatMap { choices.marksFor(it).executeAsList() }
            .filter { it.kind == mark.dbValue }
            .mapTo(mutableSetOf()) { Fingerprint(it.fingerprint) }

    /** Archived before [time], in epoch millis; see `archive_since` for marks older than archiving's clean-up. */
    fun archivedBefore(time: Long): List<Fingerprint> = choices.archivedBefore(time).executeAsList().map(::Fingerprint)

    /**
     * A file edited in place keeps its marks. Operation IDs are fixed by the pair, so repeating it adds
     * nothing; [from]'s marks stay until [releaseUnreferenced].
     */
    fun carryOver(from: Fingerprint, to: Fingerprint) =
        synchronized(lock) {
            if (from == to) return@synchronized
            val ops = marksOf(from.hex).map { Op(to.hex, it, value = ON, id = carried(from, to, it)) }
            write(ops, copy = { copyMarksOf(listOf(from.hex, to.hex)) })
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
                    .chunked(IN_CHUNK)
                    .flatMap {
                        catalog.assetMetadataQueries.referencedFingerprints(it).executeAsList().mapNotNull { r ->
                            r.fingerprint
                        }
                    }.toSet()
            val released = (hexes - referenced).associateWith(::marksOf).filterValues { it.isNotEmpty() }
            if (released.isEmpty()) return@synchronized 0
            val ops = released.flatMap { (hex, marks) -> marks.map { Op(hex, it, value = OFF, origin = LOCAL) } }
            write(ops, copy = { copyMarksOf(released.keys) })
            released.size
        }

    private fun marksOf(hex: String): List<String> = choices.marksFor(listOf(hex)).executeAsList().map { it.kind }

    private fun copyMarksOf(fingerprints: Collection<String>) =
        fingerprints.chunked(IN_CHUNK).forEach { chunk ->
            mirror.removeMarksFor(chunk)
            choices.marksFor(chunk).executeAsList().forEach { mirror.putMark(it.fingerprint, it.kind) }
        }

    // Ignored problems are this device's own: never synced, though a backup carries them.

    fun ignoredProblems(): List<Problem_ignored> = choices.ignoredProblems().executeAsList()

    fun ignore(problems: Collection<Problem_ignored>) {
        if (problems.isEmpty()) return
        write(
            emptyList(),
            copy = { problems.forEach { mirror.putIgnored(it.stage, it.content_key) } },
            local = { problems.forEach { choices.ignoreProblem(it.stage, it.content_key) } },
        )
    }

    /** Every stage's problem of [contentKeys] counts again. */
    fun unignore(contentKeys: Collection<String>) {
        if (contentKeys.isEmpty()) return
        write(
            emptyList(),
            copy = { contentKeys.chunked(IN_CHUNK).forEach(mirror::removeIgnored) },
            local = { contentKeys.chunked(IN_CHUNK).forEach(choices::unignore) },
        )
    }

    fun snapshot(): List<MarkEntry> =
        choices.marks().executeAsList().map { m ->
            MarkEntry(Fingerprint(m.fingerprint), Mark.entries.first { it.dbValue == m.kind }, m.marked_at)
        }

    data class MergeReport(
        val marksAdded: Int,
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

    /**
     * Operations on unknown fields are kept unfolded, so a newer version's choices survive a round trip;
     * ones on [RETIRED] fields are dropped.
     * One dated more than [AHEAD] ahead is held back until its time is near ([releaseHeld]), so a clock far
     * ahead or a forged file can't win every key for years, nor drag this phone's clock with it.
     *
     * @param synced came through Drive sync, so this device never publishes them again.
     */
    fun mergeLog(ops: List<LoggedOp>, synced: Boolean = false): MergeReport {
        releaseHeld()
        val (valid, malformed) =
            ops.filter { it.field !in RETIRED }.partition {
                it.field !in FIELDS ||
                    it.isWellFormed()
            }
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
        due.map { it.id }.chunked(IN_CHUNK).forEach(choices::released)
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
            valid.filter { it.field in MARK_FIELDS }.map { it.subject }.distinct(),
            synced,
        )

    private fun LoggedOp.isWellFormed(): Boolean =
        when (field) {
            in MARK_FIELDS -> {
                Fingerprint.isValid(subject) && item.isEmpty() && value in SWITCH
            }

            FOLDER -> {
                ':' in subject && item.isEmpty() && value?.isEmpty() != true
            }

            FOLDER_NAME -> {
                item.isEmpty() && value != null && DisplayName.parse(value)?.value == value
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

            in PersonChoices.FIELDS -> {
                PersonChoices.isWellFormed(this)
            }

            else -> {
                false
            }
        }

    /**
     * Counts gains on the choices, not the log, which may grow while nothing changes. Only the keys [ops]
     * touch are counted and copied: a joining device merges many batches, each would refill everything.
     */
    private fun merged(ops: List<Op>, fingerprints: List<String>, synced: Boolean): MergeReport =
        synchronized(lock) {
            val keys = ops.map { it.subject to it.field }
            val before = marksOn(keys)
            write(ops, copy = { copyKeys(keys) }, synced = synced)
            val after = marksOn(keys)
            val matched =
                fingerprints.chunked(IN_CHUNK).sumOf {
                    catalog.assetMetadataQueries
                        .referencedFingerprints(it)
                        .executeAsList()
                        .size
                }
            MergeReport(
                marksAdded = (after - before).size,
                matched = matched,
                waiting = fingerprints.size - matched,
            )
        }

    private fun marksOn(keys: List<Pair<String, String>>): Set<Pair<String, String>> {
        val marked = keys.filter { it.second in MARK_FIELDS }.toSet()
        return marked
            .map { it.first }
            .distinct()
            .chunked(IN_CHUNK)
            .flatMap { choices.marksFor(it).executeAsList() }
            .map { it.fingerprint to it.kind }
            .filterTo(mutableSetOf()) { it in marked }
    }

    private fun copyKeys(keys: List<Pair<String, String>>) {
        copyMarksOf(keys.filter { it.second in MARK_FIELDS }.map { it.first }.distinct())
        if (keys.any { it.second in FOLDER_FIELDS }) copyFolders()
    }

    /** Every key's winning operation, tombstones included. */
    fun snapshotOps(): List<LoggedOp> =
        choices.snapshotOps().executeAsList().map {
            LoggedOp(it.id, it.at, it.n, it.origin, it.subject, it.field_, it.item, it.value_)
        }

    /** After every operation logged or seen here and before any logged later, so an intent runs as of the tap. */
    fun clockNow(): ClockTime =
        synchronized(lock) {
            user.transactionWithResult {
                val stamp = Stamp(choices.clock().executeAsOne())
                val (at, n) = stamp.tick(clock.millis())
                stamp.save()
                ClockTime(at, n)
            }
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
            if (ops.any { it.field in PersonChoices.FIELDS }) peopleChanged.value++
        }

    internal fun writeChoices(ops: List<Op>) = write(ops, copy = {})

    internal fun winner(subject: String, field: String, item: String = ""): LoggedOp? =
        choices.winner(subject, field, item).executeAsOneOrNull()?.toLogged()

    internal fun itemWinners(subject: String, field: String): List<LoggedOp> =
        choices.itemWinners(subject, field).executeAsList().map { it.toLogged() }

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
                    origin = op.origin ?: LOCAL.takeIf { op.subject == PHONE_KEY } ?: stamp.origin,
                    subject = op.subject,
                    field_ = op.field,
                    item = op.item,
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
            .filter { it.second in FOLDER_FIELDS }
            .map { it.first }
            .toSet()
            .forEach(::foldFolder)
        people.fold(keys)
    }

    private fun Choice_op.toLogged() = LoggedOp(id, at, n, origin, subject, field_, item, value_)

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
        choices.itemWinners(key, EXCLUDED).executeAsList().filter { it.value_ == ON }.forEach {
            choices.putExcluded(key, it.item)
        }
    }

    private fun foldMark(fingerprint: String, kind: String) {
        val won = choices.winner(fingerprint, kind, "").executeAsOneOrNull()
        if (won?.value_ == ON) choices.setMark(fingerprint, kind, won.at) else choices.removeMark(fingerprint, kind)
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
        choices.marks().executeAsList().forEach { mirror.putMark(it.fingerprint, it.kind) }
        mirror.clearIgnored()
        ignoredProblems().forEach { mirror.putIgnored(it.stage, it.content_key) }
    }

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
    fun renameFolder(key: String, name: DisplayName): Boolean =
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
                if (moved) {
                    choices
                        .itemWinners(
                            from,
                            EXCLUDED,
                        ).executeAsList()
                        .filter { it.value_ == ON }
                } else {
                    emptyList()
                }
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
     * "Not shown" only comes from an operation or the user's choice here, never from something missing, so a
     * folder the log never named stays. One that moved to a place shown here keeps its files. Idempotent.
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
                    folders.insert(folder.kind, key.substringAfter(':'), folder.name, if (key == PHONE_KEY) 1 else 0)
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
            .take(DisplayName.MAX_LENGTH)
            .trim()
            .ifEmpty { root.take(DisplayName.MAX_LENGTH) }

    internal companion object {
        /** Raise whenever [FIELDS] grows or the fold changes: a log folded with a lower one is folded again. */
        const val FOLD_VERSION = 5L

        val AHEAD: Duration = Duration.ofDays(1)
        const val ON = "1"
        const val OFF = "0"
        const val FOLDER = "folder"
        const val FOLDER_NAME = "folderName"
        const val CRYPT_CHECK = "cryptCheck"
        const val EXCLUDED = "excluded"

        /** On a folder removed because it moved: the key of its new place. */
        const val MOVED_TO = "movedTo"

        val CHECK = Regex("[0-9a-f]{32}")

        /** This phone's clean-up; never exported. */
        const val LOCAL = "local"
        val SWITCH = setOf(ON, OFF)

        val MARK_FIELDS = Mark.entries.map { it.dbValue }.toSet()
        val FOLDER_FIELDS = setOf(FOLDER, FOLDER_NAME, CRYPT_CHECK, EXCLUDED, MOVED_TO)
        val FIELDS = MARK_FIELDS + FOLDER_FIELDS + PersonChoices.FIELDS

        /** Albums' fields, which older builds still sync, back up and export; never reuse them. */
        val RETIRED = setOf("album", "name", "cover", "item")

        fun carried(from: Fingerprint, to: Fingerprint, what: String) = "carry:${from.hex}:${to.hex}:$what"
    }
}

/**
 * Copies the problems ignored in [oldCatalog], a catalog about to be replaced, into [user]. Older builds kept
 * them only there; the rebuilt catalog's mirror is refilled from them when it opens. Repeating it adds nothing,
 * and a catalog without the table had none.
 */
fun keepIgnoredProblems(user: UserDatabase, oldCatalog: SqlDriver) {
    val table = "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'problem_ignored'"
    if (!oldCatalog.executeQuery(null, table, { QueryResult.Value(it.next().value) }, 0).value) return
    val rows = mutableListOf<Pair<String, String>>()
    oldCatalog.executeQuery(null, "SELECT stage, content_key FROM problem_ignored", { cursor ->
        while (cursor.next().value) rows += cursor.getString(0)!! to cursor.getString(1)!!
        QueryResult.Unit
    }, 0)
    user.transaction { rows.forEach { (stage, key) -> user.userQueries.ignoreProblem(stage, key) } }
}
