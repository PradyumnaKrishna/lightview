// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.backup.BackupKey
import `in`.onpy.lightview.engine.backup.Passphrase
import `in`.onpy.lightview.engine.io.DocumentVersion
import `in`.onpy.lightview.engine.io.toHex
import `in`.onpy.lightview.engine.user.ClockTime
import org.json.JSONException
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class Member(val stream: String, val signKey: ByteArray, val boxKey: ByteArray)

/**
 * One key epoch of the library: an immutable file in app
 * data named `epoch-<id>`, where [id] is the SHA-256 of its bytes, so it can't change
 * without its name changing, and writing it twice gives the same file.
 *
 * Its body holds the [parent] epoch, its author's stream ([by]), the streams it [removed],
 * its [members] with their public keys, the key it adds ([keyId]) and every key its author
 * held, wrapped by the recovery key's passphrase key (whose salt it records, for future
 * joiners), when the user asked for that recovery key ([at], the tap's hybrid-logical-clock
 * time, so the newest ask wins on every device), and one box per member but the author
 * holding that passphrase key. The author
 * signs the body with its device key; nothing in it is trusted before the signature is
 * checked against the parent's roster ([EpochTree]).
 *
 * The **genesis** has no parent, author, members, boxes or signature: the device that starts
 * the library makes it, and every member signs in at it with a card.
 */
class Epoch private constructor(
    val id: String,
    val bytes: ByteArray,
    private val body: ByteArray,
    private val signature: ByteArray?,
    val library: String,
    val parent: String?,
    val by: String?,
    val removed: Set<String>,
    val members: List<Member>,
    val keyId: String,
    val at: ClockTime?,
    val salt: ByteArray,
    private val wraps: List<Pair<String, ByteArray>>,
    private val boxes: List<ByteArray>,
) {
    /** Its name in app data. */
    val name: String get() = PREFIX + id

    /** The IDs of every key it wraps. */
    val keyIds: Set<String> get() = wraps.mapTo(mutableSetOf()) { it.first }

    fun signedBy(signKey: ByteArray): Boolean =
        signature != null && DeviceKeys.verify(signKey, SIGNED + body, signature)

    fun wrappedWith(passphraseKey: BackupKey): Boolean =
        passphraseKey.salt.contentEquals(salt) && passphraseKey.logN == BackupKey.LOG_N

    fun keys(passphraseKey: BackupKey): DataKey? {
        if (!wrappedWith(passphraseKey)) return null
        val keys =
            try {
                wraps.map { (id, wrapped) -> DataKey.generation(id, unwrap(passphraseKey, id, wrapped)) }
            } catch (_: AEADBadTagException) {
                return null
            }
        val root = keys.firstOrNull { it.id == library } ?: return null
        return DataKey(listOf(root) + keys, keyId)
    }

    fun open(own: DeviceKeys): NewPassphrase? {
        val associated = boxAssociated(keyId)
        for (box in boxes) {
            val plain = own.openBox(box, associated) ?: continue
            return try {
                val o = JSONObject(String(plain))
                NewPassphrase(
                    BackupKey.decode(unb64(o.getString("passphraseKey"))),
                    o.optString("passphrase").ifEmpty { null }?.let(Passphrase::parse),
                ).takeIf { wrappedWith(it.key) }
            } catch (_: JSONException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        }
        return null
    }

    private fun unwrap(passphraseKey: BackupKey, id: String, wrapped: ByteArray): ByteArray =
        Cipher
            .getInstance("AES/GCM/NoPadding")
            .apply {
                init(
                    Cipher.DECRYPT_MODE,
                    SecretKeySpec(passphraseKey.bytes, "AES"),
                    GCMParameterSpec(TAG_BITS, wrapped.copyOf(NONCE_BYTES)),
                )
                updateAAD(wrapAssociated(library, id))
            }.doFinal(wrapped, NONCE_BYTES, wrapped.size - NONCE_BYTES)

    companion object {
        const val FORMAT = "lightview-epoch"
        const val VERSION = 2

        /** Every epoch's name, and every card's, starts so: one listing finds them all. */
        const val PREFIX = "epoch-"

        /** An epoch holds a few KB; one larger is damaged, and not read. */
        const val MOST = 64L shl 10

        private const val MOST_KEYS = 256
        private const val MOST_MEMBERS = 64
        private const val SALT_BYTES = 16
        private const val NONCE_BYTES = 12
        private const val TAG_BITS = 128
        private val HEX_ID = Regex("[0-9a-f]{64}")
        private val KEY_ID = Regex("[0-9a-f-]{36}")
        private val SIGNED = "lightview-epoch".toByteArray() + 0.toByte()

        fun isEpoch(name: String): Boolean = name.startsWith(PREFIX) && HEX_ID.matches(name.substring(PREFIX.length))

        /**
         * The nonces derive from the passphrase key and each key's ID: a key is only ever wrapped
         * so with itself as plaintext, so no nonce is used twice for two plaintexts.
         */
        fun genesis(key: DataKey, passphraseKey: BackupKey): Epoch {
            val wraps =
                key.generations.map { g ->
                    val nonce = hmac(passphraseKey.bytes, "lightview-genesis ${g.id}".toByteArray()).copyOf(NONCE_BYTES)
                    g.id to wrap(passphraseKey, key.libraryId, g.id, g.bytes, nonce)
                }
            val body =
                body(
                    key.libraryId,
                    null,
                    null,
                    emptySet(),
                    emptyList(),
                    key.id,
                    null,
                    passphraseKey,
                    wraps,
                    emptyList(),
                )
            return assemble(body, null)
        }

        fun make(
            parent: Epoch,
            by: String,
            signer: DeviceKeys,
            key: DataKey,
            recovery: NewPassphrase,
            at: ClockTime?,
            removed: Set<String>,
            members: List<Member>,
        ): Epoch {
            val random = SecureRandom()
            val wraps =
                key.generations.map { g ->
                    g.id to
                        wrap(
                            recovery.key,
                            parent.library,
                            g.id,
                            g.bytes,
                            ByteArray(NONCE_BYTES).also(random::nextBytes),
                        )
                }
            val gift =
                JSONObject()
                    .put("passphraseKey", b64(recovery.key.encode()))
                    .apply { recovery.passphrase?.let { put("passphrase", it.text) } }
                    .toString()
                    .toByteArray()
            val boxes =
                members.filter { it.stream != by }.map { DeviceKeys.box(it.boxKey, gift, boxAssociated(key.id)) }
            val body = body(parent.library, parent.id, by, removed, members, key.id, at, recovery.key, wraps, boxes)
            return assemble(body, signer.sign(SIGNED + body.toByteArray()))
        }

        fun parse(name: String, bytes: ByteArray): Epoch? {
            if (bytes.size > MOST || name != PREFIX + sha256(bytes)) return null
            return try {
                val file = JSONObject(String(bytes))
                val bodyText = file.getString("body")
                val signature = file.optString("sig").ifEmpty { null }?.let(::unb64)
                val o = JSONObject(bodyText)
                if (o.optString("format") != FORMAT ||
                    DocumentVersion.of(o, VERSION, oldest = VERSION) != DocumentVersion.Readable
                ) {
                    return null
                }
                val scrypt = o.getJSONObject("scrypt")
                val salt = unb64(scrypt.getString("salt"))
                if (scrypt.getInt("logN") != BackupKey.LOG_N || salt.size != SALT_BYTES) return null
                val keys = o.getJSONArray("keys")
                val members = o.getJSONArray("members")
                val boxes = o.getJSONArray("boxes")
                val removed = o.getJSONArray("removed")
                if (keys.length() > MOST_KEYS ||
                    members.length() > MOST_MEMBERS ||
                    boxes.length() > MOST_MEMBERS ||
                    removed.length() > MOST_MEMBERS
                ) {
                    return null
                }
                val wraps =
                    (0 until keys.length()).map {
                        keys.getJSONObject(it).let { k -> k.getString("id") to unb64(k.getString("wrapped")) }
                    }
                val keyId = o.getString("key")
                val library = o.getString("library")
                if (wraps.any { !KEY_ID.matches(it.first) || it.second.size != NONCE_BYTES + DataKey.KEY_BYTES + 16 } ||
                    wraps.none { it.first == keyId } ||
                    wraps.none { it.first == library }
                ) {
                    return null
                }
                val parent = o.optString("parent").ifEmpty { null }
                val by = o.optString("by").ifEmpty { null }
                // The genesis alone is unsigned, and has neither parent nor author.
                if ((parent == null) != (signature == null) || (parent == null) != (by == null)) return null
                Epoch(
                    id = sha256(bytes),
                    bytes = bytes,
                    body = bodyText.toByteArray(),
                    signature = signature,
                    library = library,
                    parent = parent,
                    by = by,
                    removed = (0 until removed.length()).mapTo(mutableSetOf()) { removed.getString(it) },
                    members =
                        (0 until members.length()).map {
                            members.getJSONObject(it).let { m ->
                                Member(
                                    m.getString("stream"),
                                    unb64(m.getString("signKey")),
                                    unb64(m.getString("boxKey")),
                                )
                            }
                        },
                    keyId = keyId,
                    at = o.optJSONArray("at")?.let { ClockTime(it.getLong(0), it.getLong(1)) },
                    salt = salt,
                    wraps = wraps,
                    boxes = (0 until boxes.length()).map { unb64(boxes.getString(it)) },
                )
            } catch (_: JSONException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        }

        /** Null for an earlier app's epoch, which is passed over. */
        fun refusal(bytes: ByteArray): TurnOnRefusal? =
            try {
                val body = JSONObject(JSONObject(String(bytes)).getString("body"))
                when {
                    DocumentVersion.of(
                        body,
                        VERSION,
                        oldest = VERSION,
                    ) == DocumentVersion.Newer -> TurnOnRefusal.NewerApp

                    body.has(
                        "version",
                    ) && DocumentVersion.of(body, VERSION, oldest = VERSION) == DocumentVersion.Older -> null

                    else -> TurnOnRefusal.Damaged
                }
            } catch (_: JSONException) {
                TurnOnRefusal.Damaged
            }

        private fun assemble(body: String, signature: ByteArray?): Epoch {
            val file =
                buildString {
                    append("{\"body\":").append(JSONObject.quote(body))
                    signature?.let { append(",\"sig\":").append(JSONObject.quote(b64(it))) }
                    append("}")
                }.toByteArray()
            return checkNotNull(parse(PREFIX + sha256(file), file)) { "An epoch made here reads back" }
        }

        /** The body's JSON, written field by field in a fixed order, so the genesis is the same everywhere. */
        private fun body(
            library: String,
            parent: String?,
            by: String?,
            removed: Set<String>,
            members: List<Member>,
            keyId: String,
            at: ClockTime?,
            passphraseKey: BackupKey,
            wraps: List<Pair<String, ByteArray>>,
            boxes: List<ByteArray>,
        ): String {
            fun q(text: String) = JSONObject.quote(text)
            return buildString {
                append("{\"format\":").append(q(FORMAT))
                append(",\"version\":$VERSION,\"readVersion\":$VERSION")
                append(",\"library\":").append(q(library))
                parent?.let { append(",\"parent\":").append(q(it)) }
                by?.let { append(",\"by\":").append(q(it)) }
                append(",\"removed\":[").append(removed.sorted().joinToString(",") { q(it) }).append("]")
                append(",\"members\":[")
                append(
                    members.sortedBy { it.stream }.joinToString(",") {
                        "{\"stream\":${q(it.stream)},\"signKey\":${q(b64(it.signKey))},\"boxKey\":${q(b64(it.boxKey))}}"
                    },
                )
                append("]")
                append(",\"key\":").append(q(keyId))
                at?.let { append(",\"at\":[${it.at},${it.n}]") }
                append(
                    ",\"scrypt\":{\"salt\":${q(
                        b64(passphraseKey.salt),
                    )},\"logN\":${passphraseKey.logN},\"r\":8,\"p\":1}",
                )
                append(",\"keys\":[")
                append(wraps.joinToString(",") { (id, w) -> "{\"id\":${q(id)},\"wrapped\":${q(b64(w))}}" })
                append("]")
                append(",\"boxes\":[").append(boxes.joinToString(",") { q(b64(it)) }).append("]")
                append("}")
            }
        }

        private fun wrap(passphraseKey: BackupKey, library: String, id: String, bytes: ByteArray, nonce: ByteArray) =
            nonce +
                Cipher
                    .getInstance("AES/GCM/NoPadding")
                    .apply {
                        init(
                            Cipher.ENCRYPT_MODE,
                            SecretKeySpec(passphraseKey.bytes, "AES"),
                            GCMParameterSpec(TAG_BITS, nonce),
                        )
                        updateAAD(wrapAssociated(library, id))
                    }.doFinal(bytes)

        private fun wrapAssociated(library: String, id: String) = "lightview-epoch $library $id".toByteArray()

        private fun boxAssociated(keyId: String) = "lightview-epoch-box $keyId".toByteArray()

        internal fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).toHex()
    }
}

/** Sealed under the epoch's key, so only a holder of it wrote one, and signed by the device's own key. */
object EpochCard {
    const val FORMAT = "lightview-card"

    const val VERSION = 3

    /** A card holds a few hundred bytes. */
    const val MOST = 64L shl 10

    private fun logical(stream: String, epoch: String) = "card/$stream/$epoch"

    /** `epoch-<epoch>-<name>`, so it lists with the epochs. */
    fun name(key: DataKey, stream: String, epoch: String): String =
        "${Epoch.PREFIX}$epoch-${key.nameOf(logical(stream, epoch))}"

    fun epochOf(name: String): String? =
        name
            .removePrefix(Epoch.PREFIX)
            .takeIf { name.startsWith(Epoch.PREFIX) && it.length == 129 && it[64] == '-' }
            ?.substring(0, 64)

    fun write(data: AppData, key: DataKey, epoch: Epoch, stream: String, signer: DeviceKeys): String {
        check(key.id == epoch.keyId) { "A card is sealed under its epoch's key" }
        val name = name(key, stream, epoch.id)
        val plain =
            JSONObject()
                .put("format", FORMAT)
                .put("version", VERSION)
                .put("readVersion", VERSION)
                .put("stream", stream)
                .put("epoch", epoch.id)
                .put("signKey", b64(signer.signKey))
                .put("boxKey", b64(signer.boxKey))
                .toString()
                .toByteArray()
        val sealed = key.seal(logical(stream, epoch.id), plain)
        return data.create(name, sealed, signer.signFile(name, sealed))
    }

    fun read(key: DataKey, epoch: Epoch, file: AppDataFile, bytes: ByteArray): Member? {
        val hashed = file.name.substringAfterLast('-')
        val opened = key.open(hashed, bytes, MOST) as? DataKey.Opened.Open ?: return null
        if (opened.keyId != epoch.keyId) return null
        return try {
            val o = JSONObject(String(opened.plain))
            val member = Member(o.getString("stream"), unb64(o.getString("signKey")), unb64(o.getString("boxKey")))
            member.takeIf {
                o.optString("format") == FORMAT &&
                    DocumentVersion.of(o, VERSION, oldest = VERSION) == DocumentVersion.Readable &&
                    o.getString("epoch") == epoch.id &&
                    opened.logical == logical(it.stream, epoch.id) &&
                    DeviceKeys.verifyFile(it.signKey, file, bytes)
            }
        } catch (_: JSONException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}

/**
 * The library's epochs as one tree, from [root], and the head every device computes alike from
 * the tree alone: neither the order epochs arrive in nor the order they are looked at changes
 * which stand.
 *
 * - a child is **signed** when its author is one of the parent's [authors] (the members the
 *   parent's author named; at the genesis, which names nobody, its cards), signed it with
 *   the key the parent knows it by, and doesn't remove itself. A card lets a device read
 *   and be boxed, never author, until an epoch names it;
 * - at each fork, a child is **overruled** when an epoch on another child's branch removes
 *   an author of its own branch: a removal beats the branch its target wrote, whatever the
 *   IDs. When each of two branches removes an author of the other, both are;
 * - from the root, the **head** follows the signed child with the smallest ID that isn't
 *   overruled. Where every signed child is overruled, the library is [contested]: the head
 *   stops at their parent, unless the user chose a branch with the recovery key they were
 *   shown ([chosen]: an epoch that key opens).
 *
 * The root is trusted: the epoch this device took last, or one the user's recovery key
 * opens, followed up its parents as far as they are in Drive.
 */
class EpochTree(
    private val epochs: Map<String, Epoch>,
    private val cards: Map<String, List<Member>>,
    rootId: String,
    private val chosen: String? = null,
) {
    val root: Epoch = epochs.getValue(rootId)

    private val children = epochs.values.groupBy { it.parent }

    /**
     * Those its author named, and those that joined it since with a card (a removed device
     * included, once the user gave it the new key).
     */
    fun roster(epoch: Epoch): Map<String, Member> = named(epoch) + cards[epoch.id].orEmpty().associateBy { it.stream }

    fun authors(epoch: Epoch): Map<String, Member> = if (epoch.by == null) roster(epoch) else named(epoch)

    private fun named(epoch: Epoch) = epoch.members.filter { it.stream !in epoch.removed }.associateBy { it.stream }

    private val signed: Set<String> =
        buildSet {
            add(root.id)
            val queue = ArrayDeque(listOf(root))
            while (queue.isNotEmpty()) {
                val parent = queue.removeFirst()
                val authors = authors(parent)
                for (child in children[parent.id].orEmpty()) {
                    val signKey = child.by?.let { authors[it]?.signKey } ?: continue
                    if (child.library != root.library || child.by in child.removed || !child.signedBy(signKey)) continue
                    add(child.id)
                    queue += child
                }
            }
        }

    private fun signedChildren(id: String) = children[id].orEmpty().filter { it.id in signed }

    private fun branch(epoch: Epoch): List<Epoch> =
        buildList {
            val queue = ArrayDeque(listOf(epoch))
            while (queue.isNotEmpty()) {
                val at = queue.removeFirst()
                add(at)
                queue += signedChildren(at.id)
            }
        }

    /**
     * Signed epochs overruled at their fork. Each fork is judged on the whole of its branches
     * at once, so nothing depends on the order epochs are looked at.
     */
    private val overruled: Set<String> =
        buildSet {
            for (id in signed) {
                val forks = signedChildren(id).takeIf { it.size > 1 } ?: continue
                val branches = forks.map(::branch)
                val authors = branches.map { b -> b.mapNotNullTo(mutableSetOf()) { it.by } }
                val removes = branches.map { b -> b.flatMapTo(mutableSetOf()) { it.removed } }
                forks.forEachIndexed { i, child ->
                    if (forks.indices.any { j ->
                            j != i && (removes[j] intersect authors[i]).isNotEmpty()
                        }
                    ) {
                        add(child.id)
                    }
                }
            }
        }

    fun descends(epoch: String, ancestor: String): Boolean {
        var at: String? = epoch
        while (at != null) {
            if (at == ancestor) return true
            at = epochs[at]?.parent
        }
        return false
    }

    val chain: List<Epoch> =
        buildList {
            var at = root
            add(at)
            while (true) {
                val forks = signedChildren(at.id)
                at = forks.filter { it.id !in overruled }.minByOrNull { it.id }
                    ?: forks.firstOrNull { c -> chosen != null && descends(chosen, c.id) }
                    ?: break
                add(at)
            }
        }.asReversed()

    val head: Epoch get() = chain.first()

    /** Every branch at the head is overruled and the user chose none: no head is agreed. */
    val contested: Boolean get() = signedChildren(head.id).isNotEmpty()

    companion object {
        fun rootOf(epochs: Map<String, Epoch>, start: String, highest: String? = null): String {
            var at = start
            while (at != highest) at = epochs[at]?.parent?.takeIf { it in epochs } ?: return at
            return at
        }
    }
}
