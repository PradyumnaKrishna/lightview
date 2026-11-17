// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.backup.Passphrase
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.user.db.UserDatabase
import org.json.JSONException
import org.json.JSONObject
import java.time.Clock
import java.util.UUID

/** Where the secrets of pending intents are kept: under the Keystore, readable in the background. */
interface IntentSecrets {
    fun load(): String?

    fun save(text: String)
}

enum class IntentKind(val wire: String) {
    TurnOn("turnOn"),
    Remove("remove"),
    ChangeKey("changeKey"),
    Restore("restore"),
    Revert("revert"),
}

/**
 * A user's ask not done yet, as the app shows it: its [kind], what it is about ([target]:
 * a device's stream, or a copy's logical name) and why its last try failed ([problem]).
 */
data class IntentState(val kind: IntentKind, val target: String?, val problem: SyncProblem?)

sealed interface CopyIntent {
    val id: Long
    val copy: String

    data class Restore(override val id: Long, override val copy: String) : CopyIntent

    data class Revert(override val id: Long, override val copy: String) : CopyIntent
}

/**
 * The user's asks of the library, kept in `user.db` (`sync_intent`) until the pipeline
 * stage that publishes them finds them done: a user action never talks to Drive, it writes
 * an intent here in one transaction and asks for that stage.
 *
 * Secrets go with an intent but never into `user.db`: a new recovery key is kept in
 * [secrets] (under the Keystore) before its intent is written, so an intent never lacks
 * its key; one left without an intent by a crash in between is never read. The passphrase
 * given to turn sync on is held in memory only, as it always was: after the process ends,
 * turning on is tried with this device's own key.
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
     * Asks to remove device [stream], going on under [newKey] (null before the library signs).
     * Asked again while one is pending, the first ask stands and its key is returned, so the
     * user is never shown two keys for one removal.
     *
     * @return the recovery key the library goes on under: the user is shown it now.
     */
    @Synchronized
    fun remove(stream: String, newKey: NewPassphrase?): NewPassphrase? {
        q.ofKind(IntentKind.Remove.wire).executeAsList().firstOrNull { it.target == stream }?.let {
            return secretOf(it.secret)
        }
        add(IntentKind.Remove, stream, newKey)
        return newKey
    }

    /** Asks to make [newKey], already this device's, the library's recovery key. */
    @Synchronized
    fun changeKey(newKey: NewPassphrase): Long = add(IntentKind.ChangeKey, null, newKey)

    @Synchronized
    fun restore(copy: String): Long = add(IntentKind.Restore, copy)

    /** Asks to revert the choices to dated copy [copy] (its logical name). */
    @Synchronized
    fun revert(copy: String): Long = add(IntentKind.Revert, copy)

    /** Forgets every key intent and its secret, as turning sync off does; copy intents go too. */
    @Synchronized
    fun clear() {
        IntentKind.entries.forEach { q.doneOfKind(it.wire) }
        given.clear()
        secrets.save(JSONObject().toString())
    }

    @Synchronized
    override fun pending(): List<KeyIntent> =
        q.all().executeAsList().mapNotNull { row ->
            when (row.kind) {
                IntentKind.TurnOn.wire -> KeyIntent.TurnOn(row.id, given[row.id])
                IntentKind.Remove.wire -> KeyIntent.Remove(row.id, row.target.orEmpty(), secretOf(row.secret))
                IntentKind.ChangeKey.wire -> secretOf(row.secret)?.let { KeyIntent.ChangeKey(row.id, it) }
                else -> null
            }
        }

    @Synchronized
    fun copyIntents(): List<CopyIntent> =
        q.all().executeAsList().mapNotNull { row ->
            val copy = row.target ?: return@mapNotNull null
            when (row.kind) {
                IntentKind.Restore.wire -> CopyIntent.Restore(row.id, copy)
                IntentKind.Revert.wire -> CopyIntent.Revert(row.id, copy)
                else -> null
            }
        }

    @Synchronized
    override fun satisfied(id: Long) {
        val secret =
            q
                .all()
                .executeAsList()
                .firstOrNull { it.id == id }
                ?.secret
        q.done(id)
        given.remove(id)
        val kept = keptSecrets()
        if (secret != null && kept.has(secret)) secrets.save(kept.apply { remove(secret) }.toString())
    }

    @Synchronized
    override fun failed(id: Long, problem: SyncProblem) {
        q.failed(encode(problem), id)
    }

    @Synchronized
    fun states(): List<IntentState> =
        q.all().executeAsList().mapNotNull { row ->
            IntentKind.entries.firstOrNull { it.wire == row.kind }?.let {
                IntentState(it, row.target, row.problem?.let(::decode))
            }
        }

    /**
     * Keeps [secret] first, under a name of its own, then writes the intent naming it, so an
     * intent never lacks its key; a secret a crash left without an intent is never read.
     */
    private fun add(kind: IntentKind, target: String?, secret: NewPassphrase? = null): Long {
        val name = secret?.let { UUID.randomUUID().toString() }
        if (secret != null) secrets.save(keptSecrets().put(name, secret.toJson()).toString())
        return q.transactionWithResult {
            q.add(kind.wire, target, clock.millis(), name)
            q.lastId().executeAsOne()
        }
    }

    private fun secretOf(name: String?): NewPassphrase? =
        name?.let(keptSecrets()::optJSONObject)?.let {
            try {
                NewPassphrase.fromJson(it)
            } catch (_: JSONException) {
                null
            }
        }

    private fun keptSecrets(): JSONObject =
        try {
            secrets.load()?.let(::JSONObject) ?: JSONObject()
        } catch (_: JSONException) {
            JSONObject()
        }

    private companion object {
        fun encode(problem: SyncProblem): String =
            when (problem) {
                is SyncProblem.Unreachable -> "unreachable:${problem.error.name}"
                SyncProblem.DriveFull -> "driveFull"
                SyncProblem.KeyChanged -> "keyChanged"
                SyncProblem.PassphraseChanged -> "passphraseChanged"
                is SyncProblem.Damaged -> "damaged:${problem.files}"
                is SyncProblem.Rollback -> "rollback:${problem.device}"
                is SyncProblem.NeedsUpdate -> "needsUpdate:${problem.device}"
            }

        fun decode(text: String): SyncProblem {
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

                else -> {
                    SyncProblem.Unreachable(SourceError.Unknown)
                }
            }
        }
    }
}
