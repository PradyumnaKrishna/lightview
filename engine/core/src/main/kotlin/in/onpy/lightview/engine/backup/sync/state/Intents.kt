// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup.sync.state

import `in`.onpy.lightview.engine.backup.keys.NewPassphrase
import `in`.onpy.lightview.engine.backup.keys.Passphrase
import `in`.onpy.lightview.engine.backup.sync.SyncProblem
import `in`.onpy.lightview.engine.backup.sync.TurnOn
import `in`.onpy.lightview.engine.common.parsedOrNull
import `in`.onpy.lightview.engine.data.choices.ClockTime
import `in`.onpy.lightview.engine.user.db.Sync_intent
import `in`.onpy.lightview.engine.user.db.UserDatabase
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
    DeleteAll("deleteAll"),
}

data class IntentState(
    val id: Long,
    val kind: IntentKind,
    val target: String?,
    val problem: SyncProblem?,
    val failed: Boolean,
    val left: Int? = null,
)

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
    fun remove(stream: String, newKey: NewPassphrase, asOf: ClockTime): NewPassphrase {
        q.ofKind(IntentKind.Remove.wire).executeAsList().firstOrNull { it.target == stream }?.let { row ->
            val kept = row.secret?.let(::secretOf)
            if (kept != null) {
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
    fun nextTry(): Instant? =
        q
            .all()
            .executeAsList()
            .filter { it.gave_up == 0L }
            .mapNotNull { it.retry_at }
            .filter { it > clock.millis() }
            .minOrNull()
            ?.let(Instant::ofEpochMilli)

    @Synchronized
    override fun pending(): List<KeyIntent> =
        due().mapNotNull { row ->
            val secret = row.secret?.let { secretOf(it) ?: return@mapNotNull lost(row.id) }
            // Only removals and new keys are dated by the tap, and they always are.
            val at = ClockTime(row.clock_at ?: row.at, row.clock_n ?: 0)
            when (row.kind) {
                IntentKind.TurnOn.wire -> {
                    KeyIntent.TurnOn(row.id, given[row.id])
                }

                IntentKind.Remove.wire -> {
                    secret?.let { KeyIntent.Remove(row.id, row.target.orEmpty(), it, at) }
                        ?: lost(row.id)
                }

                IntentKind.ChangeKey.wire -> {
                    secret?.let { KeyIntent.ChangeKey(row.id, it, at) } ?: lost(row.id)
                }

                IntentKind.DeleteAll.wire -> {
                    KeyIntent.DeleteAll(row.id, row.target)
                }

                else -> {
                    null
                }
            }
        }

    private fun lost(id: Long): KeyIntent? {
        failed(id, SyncProblem.Damaged(1))
        return null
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
            q.retryLater(problem.wire, clock.millis() + minOf(wait, RETRY_MOST).toMillis(), id)
        } else {
            q.gaveUp(problem.wire, id)
        }
    }

    @Synchronized
    fun states(): List<IntentState> =
        q.all().executeAsList().mapNotNull { row ->
            IntentKind.entries.firstOrNull { it.wire == row.kind }?.let {
                IntentState(row.id, it, row.target, row.problem?.let(SyncProblem::ofWire), failed = row.gave_up != 0L)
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
            parsedOrNull {
                NewPassphrase.fromJson(JSONObject(it))
            }
        }

    companion object {
        val RETRY_FIRST: Duration = Duration.ofMinutes(2)

        val RETRY_MOST: Duration = Duration.ofHours(1)

        private const val RETRY_DOUBLINGS = 10
    }
}

/** Decided on the phone when the user acts, published to Drive later, and done once Drive shows it done. */
sealed interface KeyIntent {
    val id: Long

    /** A null [passphrase] joins with this device's own key. */
    data class TurnOn(override val id: Long, val passphrase: Passphrase?) : KeyIntent

    /** [at] is the user's tap: of two recovery keys asked on two devices, the newer is the library's. */
    data class Remove(
        override val id: Long,
        val stream: String,
        val newRecoveryKey: NewPassphrase,
        val at: ClockTime,
    ) : KeyIntent

    data class ChangeKey(override val id: Long, val newRecoveryKey: NewPassphrase, val at: ClockTime) : KeyIntent

    /** [libraryId] is kept here as the membership is gone by then; null when there was none. */
    data class DeleteAll(override val id: Long, val libraryId: String?) : KeyIntent
}

interface KeyIntents {
    fun pending(): List<KeyIntent>

    fun satisfied(id: Long)

    /**
     * A problem that passes (Drive unreachable or full) is tried again after a backoff; any other
     * fails it for good.
     */
    fun failed(id: Long, problem: SyncProblem)
}
