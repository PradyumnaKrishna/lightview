// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.backup.BackupKey
import `in`.onpy.lightview.engine.backup.Passphrase
import `in`.onpy.lightview.engine.user.ClockTime
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

class NewPassphrase(val key: BackupKey, val passphrase: Passphrase?) {
    fun toJson(): JSONObject =
        JSONObject()
            .put("passphraseKey", b64(key.encode()))
            .apply { passphrase?.let { put("passphrase", it.text) } }

    companion object {
        fun fromJson(o: JSONObject): NewPassphrase =
            NewPassphrase(
                BackupKey.decode(unb64(o.getString("passphraseKey"))),
                o.optString("passphrase").ifEmpty { null }?.let(Passphrase::parse),
            )
    }
}

/**
 * Kept until it has stood in the head's chain for the grace period: one that lost a fork is
 * published again on the winner, so no removal or key is ever lost.
 */
class Authored(
    val epoch: String,
    val keyId: String,
    val removed: Set<String>,
    val recovery: NewPassphrase,
    val at: ClockTime?,
) {
    internal fun toJson(): JSONObject =
        JSONObject()
            .put("epoch", epoch)
            .put("keyId", keyId)
            .put("removed", JSONArray(removed.toList()))
            .put("recovery", recovery.toJson())
            .apply { at?.let { put("at", JSONArray(listOf(it.at, it.n))) } }

    internal companion object {
        fun fromJson(o: JSONObject): Authored =
            Authored(
                o.getString("epoch"),
                o.getString("keyId"),
                o.getJSONArray("removed").let { a -> (0 until a.length()).mapTo(mutableSetOf()) { a.getString(it) } },
                NewPassphrase.fromJson(o.getJSONObject("recovery")),
                o.optJSONArray("at")?.let { ClockTime(it.getLong(0), it.getLong(1)) },
            )
    }
}

/**
 * [recovery] is kept here until this device adopts it, so a crash or a locked phone never loses it.
 * An epoch older than [root] put back since is never followed: its cards are gone. [chosen] is the
 * branch followed where the library is contested.
 */
data class Membership(
    val key: DataKey,
    val device: DeviceKeys? = null,
    val signedIn: String? = null,
    val genesis: String? = null,
    val head: String? = null,
    val headAt: Instant? = null,
    val recovery: NewPassphrase? = null,
    val pending: ByteArray? = null,
    val authored: List<Authored> = emptyList(),
    val root: String? = null,
    val chosen: String? = null,
) {
    /** Null before signing in: nothing this device writes is signed. */
    val signer: DeviceKeys? get() = device?.takeIf { signedIn != null }

    fun encode(): String =
        JSONObject()
            .put("dataKey", key.encode())
            .apply {
                device?.let { put("device", it.encode()) }
                signedIn?.let { put("signedIn", it) }
                genesis?.let { put("genesis", it) }
                head?.let { put("head", it) }
                headAt?.let { put("headAt", it.toEpochMilli()) }
                recovery?.let { put("recovery", it.toJson()) }
                pending?.let { put("pending", b64(it)) }
                if (authored.isNotEmpty()) put("authored", JSONArray(authored.map { it.toJson() }))
                root?.let { put("root", it) }
                chosen?.let { put("chosen", it) }
            }.toString()

    companion object {
        fun decode(text: String): Membership =
            JSONObject(text).let {
                Membership(
                    key = DataKey.decode(it.getString("dataKey")),
                    device = it.optString("device").ifEmpty { null }?.let(DeviceKeys::decode),
                    signedIn = it.optString("signedIn").ifEmpty { null },
                    genesis = it.optString("genesis").ifEmpty { null },
                    head = it.optString("head").ifEmpty { null },
                    headAt = it.optLong("headAt", -1).takeIf { at -> at >= 0 }?.let(Instant::ofEpochMilli),
                    recovery = it.optJSONObject("recovery")?.let(NewPassphrase::fromJson),
                    pending = it.optString("pending").ifEmpty { null }?.let(::unb64),
                    authored =
                        it
                            .optJSONArray("authored")
                            ?.let { a ->
                                (0 until a.length()).map { i -> Authored.fromJson(a.getJSONObject(i)) }
                            }.orEmpty(),
                    root = it.optString("root").ifEmpty { null },
                    chosen = it.optString("chosen").ifEmpty { null },
                )
            }
    }
}
