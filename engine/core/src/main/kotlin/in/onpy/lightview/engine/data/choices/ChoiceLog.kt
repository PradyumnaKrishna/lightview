// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.data.choices

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.data.db.IN_CHUNK
import `in`.onpy.lightview.engine.user.db.Choice_clock
import `in`.onpy.lightview.engine.user.db.Choice_held
import `in`.onpy.lightview.engine.user.db.Choice_op
import `in`.onpy.lightview.engine.user.db.UserDatabase
import `in`.onpy.lightview.engine.user.db.UserQueries
import java.time.Clock
import java.time.Duration
import java.util.UUID

/** Wall time [at] (epoch ms) and a counter [n] within it. */
data class ClockTime(val at: Long, val n: Long)

internal interface ChoiceKind {
    val fields: Set<String>

    fun isWellFormed(op: LoggedOp): Boolean

    /** Inside the log's `user.db` transaction. */
    fun fold(keys: Set<Pair<String, String>>) {}

    /** Inside the catalog transaction that records the mirror's generation, for a merge or a release. */
    fun copy(keys: Set<Pair<String, String>>) {}

    /** Inside the same transaction, when the mirror is refilled. */
    fun copyAll() {}

    /** After a write's two transactions committed; not after a refold. */
    fun written() {}
}

/** Each kind gets only the keys of its own fields, and none is called without any. */
internal fun List<ChoiceKind>.fold(keys: Collection<Pair<String, String>>) = forEachOwn(keys, ChoiceKind::fold)

internal fun List<ChoiceKind>.copy(keys: Collection<Pair<String, String>>) = forEachOwn(keys, ChoiceKind::copy)

private fun List<ChoiceKind>.forEachOwn(
    keys: Collection<Pair<String, String>>,
    action: ChoiceKind.(Set<Pair<String, String>>) -> Unit,
) = forEach { kind ->
    keys.filterTo(mutableSetOf()) { it.second in kind.fields }.takeIf { it.isNotEmpty() }?.let { kind.action(it) }
}

internal fun List<ChoiceKind>.kindOf(field: String): ChoiceKind? = firstOrNull { field in it.fields }

internal fun UserQueries.winnerOp(subject: String, field: String, item: String = ""): LoggedOp? =
    winner(subject, field, item).executeAsOneOrNull()?.toLogged()

internal fun UserQueries.itemWinnerOps(subject: String, field: String): List<LoggedOp> =
    itemWinners(subject, field).executeAsList().map { it.toLogged() }

internal fun LoggedOp.toOp() = ChoiceLog.Op(subject, field, item, value, id = id, at = at, n = n, origin = origin)

/**
 * The only writer of `user.db`'s log, clock, held operations, generation and fold version, of `sync_received`, and
 * of the catalog mirror's generation.
 *
 * Every change is an operation appended to a log that is never deleted, stamped by a hybrid logical clock; per key
 * the largest (at, n, id) wins and every kind the log was built with folds it in the same transaction. So merging
 * logs is idempotent, and an unhide or a deletion propagates like any choice.
 *
 * Each write commits to `user.db` first, bumping its generation, then copies to the catalog and records the
 * generation copied; after a crash in between, [syncMirror] refills the copy.
 */
class ChoiceLog internal constructor(
    private val user: UserDatabase,
    private val catalog: CatalogDatabase,
    private val clock: Clock,
    private val kinds: List<ChoiceKind>,
) {
    private val choices = user.userQueries
    private val mirror = catalog.userMirrorQueries
    private val lock = Any()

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

    /**
     * Oldest first, without this phone's clean-up. For an [unencrypted] file, what only its owner should read is left
     * out: the accounts' emails, and crypt checks, which let whoever holds one test rclone passwords offline.
     */
    fun ops(unencrypted: Boolean = false): List<LoggedOp> =
        choices
            .allOps()
            .executeAsList()
            .filter { it.origin != LOCAL && !(unencrypted && it.field_ in FolderChoices.PRIVATE) }
            .map { it.toLogged() }

    /** Every key's winning operation, tombstones included. */
    fun snapshotOps(): List<LoggedOp> = choices.snapshotOps().executeAsList().map { it.toLogged() }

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

    /** For a read and the writes it decides, with no other write in between. */
    internal fun <T> locked(block: () -> T): T = synchronized(lock, block)

    /**
     * [local] changes this device's unlogged state in the same `user.db` transaction, before the fold. [copy] must copy
     * every mirrored row [ops] and [local] change: the generation it records marks the mirror current.
     */
    internal fun write(ops: List<Op>, copy: () -> Unit, synced: Boolean = false, local: (() -> Unit)? = null) =
        synchronized(lock) {
            if (ops.isEmpty() && local == null) return@synchronized
            val generation =
                user.transactionWithResult {
                    local?.invoke()
                    append(ops, synced)
                    choices.bumpGeneration()
                    choices.generation().executeAsOne()
                }
            catalog.transaction {
                copy()
                mirror.setGeneration(generation)
            }
            kinds.filter { kind -> ops.any { it.field in kind.fields } }.forEach(ChoiceKind::written)
        }

    /**
     * Holds the operations dated more than [AHEAD] ahead until their time is near ([releaseHeld]), so a clock far
     * ahead or a forged file can't win every key, and returns the rest.
     */
    internal fun hold(ops: List<LoggedOp>, synced: Boolean): List<LoggedOp> {
        val until = clock.millis() + AHEAD.toMillis()
        val (due, ahead) = ops.partition { it.at <= until }
        if (ahead.isEmpty()) return due
        user.transaction {
            ahead.forEach {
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
        return due
    }

    /** Rows leave `choice_held` only after their write committed: a crash between merges them again. */
    internal fun releaseHeld(): Int {
        val due = choices.heldUntil(clock.millis() + AHEAD.toMillis()).executeAsList()
        if (due.isEmpty()) return 0
        due.groupBy { it.synced != 0L }.forEach { (synced, held) ->
            val keys = held.map { it.subject to it.field_ }
            write(held.map { it.toLogged().toOp() }, copy = { kinds.copy(keys) }, synced = synced)
        }
        due.map { it.id }.chunked(IN_CHUNK).forEach(choices::released)
        return due.size
    }

    /** True when it refilled the mirror. Folding is pure, so a refold ignores the order operations arrived in. */
    internal fun syncMirror(): Boolean =
        synchronized(lock) {
            val refold = choices.foldedWith().executeAsOne() < FOLD_VERSION
            if (refold) {
                user.transaction {
                    kinds.fold(choices.keys().executeAsList().map { it.subject to it.field_ })
                    choices.setFoldedWith(FOLD_VERSION)
                    choices.bumpGeneration()
                }
            }
            val generation = choices.generation().executeAsOne()
            if (!refold && mirror.generation().executeAsOne() == generation) return@synchronized false
            catalog.transaction {
                kinds.forEach(ChoiceKind::copyAll)
                mirror.setGeneration(generation)
            }
            true
        }

    /** Must run inside a `user.db` transaction. */
    private fun append(ops: List<Op>, synced: Boolean) {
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
        kinds.fold(ops.map { it.subject to it.field })
    }

    /**
     * The hybrid logical clock: a local operation is stamped after every one seen, even
     * when the wall clock went back or an import carried a time ahead of it.
     */
    private inner class Stamp(row: Choice_clock) {
        private var at = row.at
        private var n = row.n
        val origin: String = row.origin.ifEmpty { UUID.randomUUID().toString() }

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

    internal companion object {
        /** Raise whenever a kind's fields or its fold change: a log folded with a lower one is folded again. */
        const val FOLD_VERSION = 6L

        private val AHEAD: Duration = Duration.ofDays(1)
        const val ON = "1"
        const val OFF = "0"

        /** This phone's clean-up; never exported. */
        const val LOCAL = "local"
        val SWITCH = setOf(ON, OFF)

        /** Albums' fields, which older builds still sync, back up and export; never reuse them. */
        val RETIRED = setOf("album", "name", "cover", "item")
    }
}
