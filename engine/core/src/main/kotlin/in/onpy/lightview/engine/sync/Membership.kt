// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.backup.BackupKey
import `in`.onpy.lightview.engine.backup.Passphrase
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.util.Base64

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
 * An epoch this device published ([epoch]), with the streams it [removed] and the
 * [recovery] key it was published under, kept until it has stood in the head's chain for
 * the grace period: one that lost a fork is published again on the winner ([Keys]), so
 * neither a removal nor a key this device sealed under is ever lost.
 */
class Authored(val epoch: String, val keyId: String, val removed: Set<String>, val recovery: NewPassphrase) {
    internal fun toJson(): JSONObject =
        JSONObject()
            .put("epoch", epoch)
            .put("keyId", keyId)
            .put("removed", JSONArray(removed.toList()))
            .put("recovery", recovery.toJson())

    internal companion object {
        fun fromJson(o: JSONObject): Authored =
            Authored(
                o.getString("epoch"),
                o.getString("keyId"),
                o.getJSONArray("removed").let { a -> (0 until a.length()).mapTo(mutableSetOf()) { a.getString(it) } },
                NewPassphrase.fromJson(o.getJSONObject("recovery")),
            )
    }
}

/**
 * What this device keeps of its place in the library (the Android engine keeps it under the
 * Keystore, in no-backup storage, readable in the background): every data key it holds
 * ([key], sealing under the head's), and this device's own keys ([device]) and the stream it
 * signed in as ([signedIn]).
 *
 * Before the library has key epochs, [keyringFile] and [salt] are the keyring's Drive file
 * and its salt when this device last joined or wrapped it. From then on, [head] is the epoch
 * this device took last (when: [headAt]), [recovery] that epoch's recovery key as its box or
 * the user gave it (kept here until this device keeps it as its own, so a crash or a locked
 * phone never loses it), [pending] an epoch written here and not yet seen in Drive, and
 * [authored] the epochs this device published that may still lose a fork.
 */
data class Membership(
    val key: DataKey,
    val device: DeviceKeys? = null,
    val signedIn: String? = null,
    val keyringFile: String? = null,
    val salt: ByteArray? = null,
    val head: String? = null,
    val headAt: Instant? = null,
    val recovery: NewPassphrase? = null,
    val pending: ByteArray? = null,
    val authored: List<Authored> = emptyList(),
) {
    /** Null before signing in: nothing this device writes is signed. */
    val signer: DeviceKeys? get() = device?.takeIf { signedIn != null }

    fun encode(): String =
        JSONObject()
            .put("dataKey", key.encode())
            .apply {
                device?.let { put("device", it.encode()) }
                signedIn?.let { put("signedIn", it) }
                keyringFile?.let { put("keyring", it) }
                salt?.let { put("salt", b64(it)) }
                head?.let { put("head", it) }
                headAt?.let { put("headAt", it.toEpochMilli()) }
                recovery?.let { put("recovery", it.toJson()) }
                pending?.let { put("pending", b64(it)) }
                if (authored.isNotEmpty()) put("authored", JSONArray(authored.map { it.toJson() }))
            }.toString()

    companion object {
        /**
         * What [encode] wrote. One kept before key epochs holds the keyring file and salt, and
         * may hold a recovery key still to keep (`adopting`); a rotation it had pending is
         * dropped, as epochs replace rotations.
         */
        fun decode(text: String): Membership =
            JSONObject(text).let {
                Membership(
                    key = DataKey.decode(it.getString("dataKey")),
                    device = it.optString("device").ifEmpty { null }?.let(DeviceKeys::decode),
                    signedIn = it.optString("signedIn").ifEmpty { null },
                    keyringFile = it.optString("keyring").ifEmpty { null },
                    salt = it.optString("salt").ifEmpty { null }?.let { s -> Base64.getDecoder().decode(s) },
                    head = it.optString("head").ifEmpty { null },
                    headAt = it.optLong("headAt", -1).takeIf { at -> at >= 0 }?.let(Instant::ofEpochMilli),
                    recovery =
                        (it.optJSONObject("recovery") ?: it.optJSONObject("adopting"))?.let(NewPassphrase::fromJson),
                    pending = it.optString("pending").ifEmpty { null }?.let(::unb64),
                    authored =
                        it
                            .optJSONArray("authored")
                            ?.let { a ->
                                (0 until a.length()).map { i -> Authored.fromJson(a.getJSONObject(i)) }
                            }.orEmpty(),
                )
            }
    }
}
