// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.backup.BackupKey
import `in`.onpy.lightview.engine.backup.Passphrase
import `in`.onpy.lightview.engine.io.DocumentVersion
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * A member device's card at generation [gen] of the data key, `card/<stream>/<gen>`:
 * the public keys it signs with ([signKey]) and takes boxes
 * with ([boxKey]). Sealed under that generation, so only a holder of it wrote one, and
 * signed by [by]: the device itself, or the member that rotated the key and carried it over.
 */
class Card(val stream: String, val gen: Int, val signKey: ByteArray, val boxKey: ByteArray, val by: String) {
    val logical: Logical get() = Logical.card(stream, gen)

    fun encode(): ByteArray =
        JSONObject()
            .put("format", FORMAT)
            .put("version", VERSION)
            .put("readVersion", VERSION)
            .put("stream", stream)
            .put("gen", gen)
            .put("signKey", b64(signKey))
            .put("boxKey", b64(boxKey))
            .put("by", by)
            .toString()
            .toByteArray()

    companion object {
        const val FORMAT = "lightview-card"
        const val VERSION = 1

        /** The card sealed as [logical] in [plain]; null unless it names the device and generation its name does. */
        fun decode(logical: Logical, plain: ByteArray): Card? =
            try {
                val root = JSONObject(String(plain))
                if (root.optString("format") != FORMAT ||
                    DocumentVersion.of(root, VERSION, oldest = VERSION) != DocumentVersion.Readable
                ) {
                    null
                } else {
                    Card(
                        root.getString("stream"),
                        root.getInt("gen"),
                        unb64(root.getString("signKey")),
                        unb64(root.getString("boxKey")),
                        root.getString("by"),
                    ).takeIf { it.logical == logical }
                }
            } catch (_: JSONException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
    }
}

/**
 * The library's members at the current generation of the data key: each device's signing
 * key, by its stream, from the cards read and checked ([SyncStore.sawCard]). A file whose
 * writer isn't here waits; one here but not signed by it is refused ([DataKey.read]).
 */
class Roster(private val cards: Map<String, Card>) {
    /** The key device [stream] signs with, or null when it is no member at this generation. */
    fun signKeyOf(stream: String): ByteArray? = cards[stream]?.signKey

    /** Every member's card. */
    val members: Collection<Card> get() = cards.values

    /**
     * A stamp that changes whenever the members do: files that waited under another stamp are
     * read again ([SyncStore.waiting]).
     */
    val stamp: String get() = cards.keys.sorted().joinToString(",")
}

/**
 * What a member's box in the keyring holds: every generation
 * of the data key, and the new passphrase key (and, when the rotating device could read it,
 * the passphrase), signed by the device [by] that rotated, for the device [to], with the
 * devices the rotation [removed].
 */
class MemberGift(
    val by: String,
    val to: String,
    val key: DataKey,
    val passphraseKey: BackupKey,
    val passphrase: Passphrase?,
    val removed: Set<String> = emptySet(),
) {
    /** The box for [card]'s device, signed with [signer], under keyring generation [keyId]. */
    fun box(card: Card, signer: DeviceKeys, keyId: String): ByteArray {
        val body =
            JSONObject()
                .put("by", by)
                .put("to", to)
                .put("keys", key.encode())
                .put("passphraseKey", b64(passphraseKey.encode()))
                .apply { passphrase?.let { put("passphrase", it.text) } }
                .put("removed", JSONArray(removed.toList()))
                .toString()
        val signed = JSONObject().put("body", body).put("sig", b64(signer.sign(body.toByteArray()))).toString()
        return DeviceKeys.box(card.boxKey, signed.toByteArray(), associated(keyId))
    }

    companion object {
        /** What a box is bound to: the keyring generation it was made for. */
        fun associated(keyId: String) = "lightview-member $keyId".toByteArray()

        /**
         * The gift in [box] for [own], made for the keyring whose current generation is
         * [keyId] and signed by a device [roster] lists; null when the box is another
         * device's, altered, or signed by a device that is no member.
         */
        fun open(box: ByteArray, own: DeviceKeys, keyId: String, roster: Roster): MemberGift? {
            val plain = own.openBox(box, associated(keyId)) ?: return null
            return try {
                val signed = JSONObject(String(plain))
                val body = signed.getString("body")
                val root = JSONObject(body)
                val signKey = roster.signKeyOf(root.getString("by")) ?: return null
                if (!DeviceKeys.verify(signKey, body.toByteArray(), unb64(signed.getString("sig")))) return null
                MemberGift(
                    root.getString("by"),
                    root.getString("to"),
                    DataKey.decode(root.getString("keys")),
                    BackupKey.decode(unb64(root.getString("passphraseKey"))),
                    root.optString("passphrase").ifEmpty { null }?.let(Passphrase::parse),
                    root.optJSONArray("removed")?.let { a ->
                        (0 until a.length()).mapTo(mutableSetOf()) { a.getString(it) }
                    }
                        ?: emptySet(),
                )
            } catch (_: JSONException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            } catch (_: IndexOutOfBoundsException) {
                null
            }
        }
    }
}
