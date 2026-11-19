// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.backup.Passphrase
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.user.ClockTime
import `in`.onpy.lightview.engine.user.db.Sync_intent
import `in`.onpy.lightview.engine.user.db.UserDatabase
import org.json.JSONException
import org.json.JSONObject
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** One secret that can't be read never touches another. */
interface IntentSecrets {
    fun load(name: String): String?

    /** Whole or not at all. */
    fun save(name: String, text: String)

    fun delete(name: String)

    fun names(): Set<String>
}

enum class IntentKind(val wire: String) {
    TurnOn("turnOn"),
    Remove("remove"),
    ChangeKey("changeKey"),
    Restore("restore"),
    Revert("revert"),
    DeleteAll("deleteAll"),
}

/**
 * A user's ask not done yet, as the app shows it: its [kind], what it is about ([target]:
 * a device's stream, or a copy's logical name) and why its last try failed ([problem]).
 * One that [failed] for good is never tried again; it stays until the user cancels it
 * ([Intents.cancel], by [id]).
 */
data class IntentState(
    val id: Long,
    val kind: IntentKind,
    val target: String?,
    val problem: SyncProblem?,
    val failed: Boolean,
)

sealed interface CopyIntent {
    val id: Long
    val copy: String

    data class Restore(override val id: Long, override val copy: String) : CopyIntent

    /**
     * Done as of [asOf], the user's tap, so a change made since still wins; null for one
     * asked before taps were dated, done as of when it runs.
     */
    data class Revert(override val id: Long, override val copy: String, val asOf: ClockTime?) : CopyIntent
}

/**
 * A user action never talks to Drive: it writes an intent here in one transaction and asks for the
 * stage that publishes it. Secrets never go into `user.db`: a new recovery key is kept in [secrets]
 * before its intent, so an intent never lacks its key. The passphrase given to turn sync on is held
 * in memory only.
 */
class Intents(db: UserDatabase, private val secrets: IntentSecrets, private val clock: Clock) : KeyIntents {
    private val q = db.intentQueries
    private val given = mutableMapOf<Long, Passphrase>()

    @Synchronized
    fun turnOn(passphrase: Passphrase?): Long {
        q.doneOfKind(IntentKind.TurnOn.wire)
        given.clear()
        return add(IntentKind.TurnOn, null).also { id -> passphrase?.let { given[id] = it } }
    }

    /**
     * Asked again while one is pending, the first ask stands and its key is returned, so the user
     * is never shown two keys for one removal.
     */
    @Synchronized
    fun remove(stream: String, newKey: NewPassphrase?, asOf: ClockTime): NewPassphrase? {
        q.ofKind(IntentKind.Remove.wire).executeAsList().firstOrNull { it.target == stream }?.let { row ->
            val kept = row.secret?.let(::secretOf)
            if (row.secret == null || kept != null) {
                // Asked again after it failed for good: it is tried once more.
                q.retryNow(row.id)
                return kept
            }
            // Its key can't be read any more: asked afresh, under the key drawn now.
            satisfied(row.id)
        }
        add(IntentKind.Remove, stream, newKey, asOf)
        return newKey
    }

    @Synchronized
    fun changeKey(newKey: NewPassphrase, asOf: ClockTime): Long = add(IntentKind.ChangeKey, null, newKey, asOf)

    @Synchronized
    fun restore(copy: String): Long = add(IntentKind.Restore, copy)

    @Synchronized
    fun revert(copy: String, asOf: ClockTime): Long = add(IntentKind.Revert, copy, asOf = asOf)

    @Synchronized
    fun deleteAll(libraryId: String?): Long {
        q.ofKind(IntentKind.DeleteAll.wire).executeAsList().firstOrNull()?.let { row ->
            q.retryNow(row.id)
            return row.id
        }
        return add(IntentKind.DeleteAll, libraryId)
    }

    /** A deletion of Drive's data stays: it runs with sync off, until done or cancelled. */
    @Synchronized
    fun clear() {
        IntentKind.entries.filter { it != IntentKind.DeleteAll }.forEach { q.doneOfKind(it.wire) }
        given.clear()
        secrets.names().forEach(secrets::delete)
    }

    @Synchronized
    fun cancel(id: Long): Boolean {
        q.byId(id).executeAsOneOrNull() ?: return false
        satisfied(id)
        return true
    }

    @Synchronized
    fun nextTry(kinds: Set<IntentKind>): Instant? =
        q
            .all()
            .executeAsList()
            .filter { row -> row.gave_up == 0L && kinds.any { it.wire == row.kind } }
            .mapNotNull { it.retry_at }
            .filter { it > clock.millis() }
            .minOrNull()
            ?.let(Instant::ofEpochMilli)

    @Synchronized
    override fun pending(): List<KeyIntent> =
        due().mapNotNull { row ->
            val secret = row.secret?.let { secretOf(it) ?: return@mapNotNull lost(row.id) }
            // Asked before taps were dated: as of when it was asked.
            val at = ClockTime(row.clock_at ?: row.at, row.clock_n ?: 0)
            when (row.kind) {
                IntentKind.TurnOn.wire -> KeyIntent.TurnOn(row.id, given[row.id])
                IntentKind.Remove.wire -> KeyIntent.Remove(row.id, row.target.orEmpty(), secret, at)
                IntentKind.ChangeKey.wire -> secret?.let { KeyIntent.ChangeKey(row.id, it, at) } ?: lost(row.id)
                IntentKind.DeleteAll.wire -> KeyIntent.DeleteAll(row.id, row.target)
                else -> null
            }
        }

    private fun lost(id: Long): KeyIntent? {
        failed(id, SyncProblem.Damaged(1))
        return null
    }

    @Synchronized
    fun copyIntents(): List<CopyIntent> =
        due().mapNotNull { row ->
            val copy = row.target ?: return@mapNotNull null
            when (row.kind) {
                IntentKind.Restore.wire -> {
                    CopyIntent.Restore(row.id, copy)
                }

                IntentKind.Revert.wire -> {
                    CopyIntent.Revert(row.id, copy, row.clock_at?.let { ClockTime(it, row.clock_n ?: 0) })
                }

                else -> {
                    null
                }
            }
        }

    @Synchronized
    override fun satisfied(id: Long) {
        val secret = q.byId(id).executeAsOneOrNull()?.secret
        q.done(id)
        given.remove(id)
        secret?.let(secrets::delete)
    }

    @Synchronized
    override fun failed(id: Long, problem: SyncProblem) {
        val row = q.byId(id).executeAsOneOrNull() ?: return
        if (problem is SyncProblem.Unreachable || problem == SyncProblem.DriveFull) {
            val wait = RETRY_FIRST.multipliedBy(1L shl row.tries.toInt().coerceAtMost(RETRY_DOUBLINGS))
            q.retryLater(encode(problem), clock.millis() + minOf(wait, RETRY_MOST).toMillis(), id)
        } else {
            q.gaveUp(encode(problem), id)
        }
    }

    @Synchronized
    fun states(): List<IntentState> =
        q.all().executeAsList().mapNotNull { row ->
            IntentKind.entries.firstOrNull { it.wire == row.kind }?.let {
                IntentState(row.id, it, row.target, row.problem?.let(::decode), failed = row.gave_up != 0L)
            }
        }

    private fun due(): List<Sync_intent> =
        q.all().executeAsList().filter { row ->
            row.gave_up == 0L && (row.retry_at ?: Long.MIN_VALUE) <= clock.millis()
        }

    /** Secrets a crash left without an intent go first. */
    private fun add(kind: IntentKind, target: String?, secret: NewPassphrase? = null, asOf: ClockTime? = null): Long {
        val name = secret?.let { UUID.randomUUID().toString() }
        if (name != null) {
            val named =
                q
                    .all()
                    .executeAsList()
                    .mapNotNull { it.secret }
                    .toSet()
            (secrets.names() - named).forEach(secrets::delete)
            secrets.save(name, secret.toJson().toString())
        }
        return q.transactionWithResult {
            q.add(kind.wire, target, clock.millis(), name, asOf?.at, asOf?.n)
            q.lastId().executeAsOne()
        }
    }

    private fun secretOf(name: String): NewPassphrase? =
        secrets.load(name)?.let {
            try {
                NewPassphrase.fromJson(JSONObject(it))
            } catch (_: JSONException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        }

    companion object {
        val RETRY_FIRST: Duration = Duration.ofMinutes(2)

        val RETRY_MOST: Duration = Duration.ofHours(1)

        private const val RETRY_DOUBLINGS = 10

        private fun encode(problem: SyncProblem): String =
            when (problem) {
                is SyncProblem.Unreachable -> "unreachable:${problem.error.name}"

                SyncProblem.DriveFull -> "driveFull"

                SyncProblem.KeyChanged -> "keyChanged"

                SyncProblem.PassphraseChanged -> "passphraseChanged"

                is SyncProblem.Damaged -> "damaged:${problem.files}"

                is SyncProblem.Rollback -> "rollback:${problem.device}"

                is SyncProblem.NeedsUpdate -> "needsUpdate:${problem.device}"

                // When is left out: an intent shows only why it failed.
                is SyncProblem.LibraryDeleted -> "libraryDeleted:${problem.device.orEmpty()}"

                SyncProblem.LibraryGone -> "libraryGone"
            }

        private fun decode(text: String): SyncProblem {
            val detail = text.substringAfter(':', "")
            return when (text.substringBefore(':')) {
                "unreachable" -> {
                    SyncProblem.Unreachable(
                        SourceError.entries.firstOrNull { it.name == detail } ?: SourceError.Unknown,
                    )
                }

                "driveFull" -> {
                    SyncProblem.DriveFull
                }

                "keyChanged" -> {
                    SyncProblem.KeyChanged
                }

                "passphraseChanged" -> {
                    SyncProblem.PassphraseChanged
                }

                "damaged" -> {
                    SyncProblem.Damaged(detail.toIntOrNull() ?: 1)
                }

                "rollback" -> {
                    SyncProblem.Rollback(detail)
                }

                "needsUpdate" -> {
                    SyncProblem.NeedsUpdate(detail)
                }

                "libraryDeleted" -> {
                    SyncProblem.LibraryDeleted(detail.ifEmpty { null }, at = null)
                }

                "libraryGone" -> {
                    SyncProblem.LibraryGone
                }

                else -> {
                    SyncProblem.Unreachable(SourceError.Unknown)
                }
            }
        }
    }
}
