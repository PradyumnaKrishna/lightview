// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup.sync.crypto

import `in`.onpy.lightview.engine.backup.DocumentVersion
import `in`.onpy.lightview.engine.backup.keys.BackupKey
import `in`.onpy.lightview.engine.backup.keys.NewPassphrase
import `in`.onpy.lightview.engine.backup.sync.space.AppData
import `in`.onpy.lightview.engine.backup.sync.space.AppDataFile
import `in`.onpy.lightview.engine.common.hmac
import `in`.onpy.lightview.engine.common.objects
import `in`.onpy.lightview.engine.common.optText
import `in`.onpy.lightview.engine.common.parsedOrNull
import `in`.onpy.lightview.engine.common.strings
import `in`.onpy.lightview.engine.common.toHex
import `in`.onpy.lightview.engine.data.choices.ClockTime
import org.json.JSONException
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.io.encoding.Base64

class Member(val stream: String, val signKey: ByteArray, val boxKey: ByteArray)

/**
 * Named by the SHA-256 of its bytes, so it can't change without its name changing, and writing it
 * twice gives the same file. Nothing in it is trusted before its signature is checked against the
 * parent's roster ([EpochTree]). [at] is the hybrid-logical-clock time of the recovery key's ask,
 * so the newest ask wins on every device. The genesis has no parent, author, members, boxes or
 * signature.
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
    val name: String get() = PREFIX + id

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
            return parsedOrNull { NewPassphrase.fromJson(JSONObject(String(plain))).takeIf { wrappedWith(it.key) } }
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
            val gift = recovery.toJson().toString().toByteArray()
            val boxes =
                members.filter { it.stream != by }.map { DeviceKeys.box(it.boxKey, gift, boxAssociated(key.id)) }
            val body = body(parent.library, parent.id, by, removed, members, key.id, at, recovery.key, wraps, boxes)
            return assemble(body, signer.sign(SIGNED + body.toByteArray()))
        }

        fun parse(name: String, bytes: ByteArray): Epoch? {
            if (bytes.size > MOST || name != PREFIX + sha256(bytes)) return null
            return parsedOrNull {
                val file = JSONObject(String(bytes))
                val bodyText = file.getString("body")
                val signature = file.optText("sig")?.let { Base64.decode(it) }
                val o = JSONObject(bodyText)
                if (o.optString("format") != FORMAT ||
                    DocumentVersion.of(o, VERSION, oldest = VERSION) != DocumentVersion.Readable
                ) {
                    return null
                }
                val scrypt = o.getJSONObject("scrypt")
                val salt = Base64.decode(scrypt.getString("salt"))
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
                    keys.objects().map { k -> k.getString("id") to Base64.decode(k.getString("wrapped")) }
                val keyId = o.getString("key")
                val library = o.getString("library")
                if (wraps.any { !KEY_ID.matches(it.first) || it.second.size != NONCE_BYTES + DataKey.KEY_BYTES + 16 } ||
                    wraps.none { it.first == keyId } ||
                    wraps.none { it.first == library }
                ) {
                    return null
                }
                val parent = o.optText("parent")
                val by = o.optText("by")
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
                    removed = removed.strings().toSet(),
                    members =
                        members.objects().map { m ->
                            Member(
                                m.getString("stream"),
                                Base64.decode(m.getString("signKey")),
                                Base64.decode(m.getString("boxKey")),
                            )
                        },
                    keyId = keyId,
                    at = o.optJSONArray("at")?.let { ClockTime(it.getLong(0), it.getLong(1)) },
                    salt = salt,
                    wraps = wraps,
                    boxes = boxes.strings().map { Base64.decode(it) },
                )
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
                    signature?.let { append(",\"sig\":").append(JSONObject.quote(Base64.encode(it))) }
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
                        val stream = q(it.stream)
                        val sign = q(Base64.encode(it.signKey))
                        val box = q(Base64.encode(it.boxKey))
                        "{\"stream\":$stream,\"signKey\":$sign,\"boxKey\":$box}"
                    },
                )
                append("]")
                append(",\"key\":").append(q(keyId))
                at?.let { append(",\"at\":[${it.at},${it.n}]") }
                append(
                    ",\"scrypt\":{\"salt\":${q(
                        Base64.encode(passphraseKey.salt),
                    )},\"logN\":${passphraseKey.logN},\"r\":8,\"p\":1}",
                )
                append(",\"keys\":[")
                append(wraps.joinToString(",") { (id, w) -> "{\"id\":${q(id)},\"wrapped\":${q(Base64.encode(w))}}" })
                append("]")
                append(",\"boxes\":[").append(boxes.joinToString(",") { q(Base64.encode(it)) }).append("]")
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
                .put("signKey", Base64.encode(signer.signKey))
                .put("boxKey", Base64.encode(signer.boxKey))
                .toString()
                .toByteArray()
        val sealed = key.seal(logical(stream, epoch.id), plain)
        return data.create(name, sealed, signer.signFile(name, sealed))
    }

    fun read(key: DataKey, epoch: Epoch, file: AppDataFile, bytes: ByteArray): Member? {
        val hashed = file.name.substringAfterLast('-')
        val opened = key.open(hashed, bytes, MOST) as? DataKey.Opened.Open ?: return null
        if (opened.keyId != epoch.keyId) return null
        return parsedOrNull {
            val o = JSONObject(String(opened.plain))
            val member =
                Member(
                    o.getString("stream"),
                    Base64.decode(o.getString("signKey")),
                    Base64.decode(o.getString("boxKey")),
                )
            member.takeIf {
                o.optString("format") == FORMAT &&
                    DocumentVersion.of(o, VERSION, oldest = VERSION) == DocumentVersion.Readable &&
                    o.getString("epoch") == epoch.id &&
                    opened.logical == logical(it.stream, epoch.id) &&
                    DeviceKeys.verifyFile(it.signKey, file, bytes)
            }
        }
    }
}

class Roster(private val signKeys: Map<String, ByteArray>) {
    fun signKeyOf(stream: String): ByteArray? = signKeys[stream]

    val streams: Set<String> get() = signKeys.keys

    /** Changes whenever the members do, so files that waited under another stamp are read again. */
    val stamp: String get() = signKeys.keys.sorted().joinToString(",")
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
