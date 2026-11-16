// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.backup.BackupKey
import `in`.onpy.lightview.engine.backup.Passphrase
import `in`.onpy.lightview.engine.io.DocumentVersion
import `in`.onpy.lightview.engine.io.readBytesUpTo
import `in`.onpy.lightview.engine.io.toHex
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The library's data keys: one random key per generation, the
 * same on every member device, never stored unwrapped outside the phone's Keystore.
 * Everything Light View keeps in Drive's app data is sealed under keys derived from them.
 *
 * - **Sealing** uses the current (highest) generation; **opening** the generation the file's
 *   header names ([Opened.OtherKey] when this device doesn't hold it), so files sealed before
 *   a rotation still open for members.
 * - **Names, tags and item IDs** derive from generation 1, the library's root, through every
 *   rotation: nothing is renamed or sent again when the key changes, and every device
 *   computes the same item IDs. A device removed still tells files apart; it reads none
 *   sealed after it was removed.
 *
 * [id] names the current generation; [libraryId] (generation 1's) names the library.
 */
class DataKey internal constructor(generations: List<Generation>) {
    /** One generation of the key: its number [gen] (from 1), random [id] and bytes. */
    class Generation internal constructor(val gen: Int, val id: String, internal val bytes: ByteArray)

    /** Every generation held, oldest first: 1 to [gen], none missing. */
    val generations: List<Generation> = generations.sortedBy { it.gen }

    init {
        require(this.generations.map { it.gen } == (1..this.generations.size).toList()) {
            "Generations run from 1 with none missing"
        }
    }

    private val root = this.generations.first()

    /** The generation new files are sealed under. */
    private val current = this.generations.last()

    /** The current generation's ID. */
    val id: String get() = current.id

    /** The current generation's number. */
    val gen: Int get() = current.gen

    /** The library's ID: its first generation's, the same through every rotation. */
    val libraryId: String get() = root.id

    private val sealKeys =
        this.generations.associate {
            it.id to
                SecretKeySpec(derive(it.bytes, "lightview-sync seal"), "AES")
        }
    private val nameKey = derive(root.bytes, "lightview-sync names")
    private val tagKey = derive(root.bytes, "lightview-sync tags")
    private val itemKey = derive(root.bytes, "lightview-sync items")

    /**
     * The opaque Drive file name for [logical] (`ops/<stream>/<seq>`, `snap/<stream>/<gen>`):
     * HMAC-SHA256 under a key of its own, so names reveal nothing and only key holders can
     * tell which file is which.
     */
    fun nameOf(logical: String): String = hmac(nameKey, logical.toByteArray()).toHex()

    /**
     * The app property `t` of a file of [kind] whose Drive name is [driveName]: 16 hex
     * characters of HMAC-SHA256 under a key of its own. Every file but the keyring carries
     * one, the same shape on each, so a key holder classifies a whole listing without
     * reading a file, and Google or a stolen token learns nothing from it.
     */
    fun tagOf(kind: FileKind, driveName: String): String =
        hmac(tagKey, kind.wire.toByteArray() + 0.toByte() + driveName.toByteArray()).toHex().take(TAG_HEX)

    fun kindOf(file: AppDataFile): FileKind? =
        file.properties[TAG]?.let { tag -> FileKind.entries.firstOrNull { tagOf(it, file.name) == tag } }

    fun propertiesOf(kind: FileKind, driveName: String): Map<String, String> = mapOf(TAG to tagOf(kind, driveName))

    /**
     * The pack's name and the item's ID are associated data, so an item moved or swapped is
     * refused. Not compressed: items are already (gzip, WebP), and each is read on its own by
     * range.
     */
    fun sealItem(pack: String, itemId: String, plain: ByteArray): ByteArray {
        val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        return nonce + itemCipher(Cipher.ENCRYPT_MODE, current.id, nonce, pack, itemId).doFinal(plain)
    }

    /** An item carries no key ID: each generation is tried, newest first. */
    fun openItem(pack: String, itemId: String, sealed: ByteArray): ByteArray? {
        if (sealed.size < NONCE_BYTES + TAG_BITS / 8) return null
        for (generation in generations.asReversed()) {
            try {
                return itemCipher(Cipher.DECRYPT_MODE, generation.id, sealed.copyOf(NONCE_BYTES), pack, itemId)
                    .doFinal(sealed, NONCE_BYTES, sealed.size - NONCE_BYTES)
            } catch (_: AEADBadTagException) {
            }
        }
        return null
    }

    private fun itemCipher(mode: Int, keyId: String, nonce: ByteArray, pack: String, itemId: String) =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, sealKeys.getValue(keyId), GCMParameterSpec(TAG_BITS, nonce))
            updateAAD(
                ITEM_MAGIC + keyId.toByteArray() + 0.toByte() + pack.toByteArray() + 0.toByte() + itemId.toByteArray(),
            )
        }

    /**
     * The same on every device of the library, so a device tells what Drive already carries;
     * nothing to anyone else.
     */
    fun itemId(fingerprint: String, kind: String, version: Long): String =
        hmac(itemKey, "$fingerprint\u0000$kind\u0000$version".toByteArray()).toHex().take(ITEM_HEX)

    /**
     * Seals [plain] for a file named [logical] under the current generation: gzip, padded to
     * a power of two of at least 4 KiB so sizes reveal little, then AES-256-GCM with a random
     * nonce. The logical name is inside, and [open] checks it against the file's Drive name,
     * so a renamed or swapped file is refused.
     */
    fun seal(logical: String, plain: ByteArray): ByteArray =
        sealPacked(gzip(JSONObject().put("name", logical).toString().toByteArray() + 0.toByte() + plain))

    internal fun sealPacked(packed: ByteArray): ByteArray {
        val padded =
            ByteBuffer
                .allocate(padTo(Int.SIZE_BYTES + packed.size))
                .putInt(packed.size)
                .put(packed)
                .array()
        val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        val sealed = cipher(Cipher.ENCRYPT_MODE, current.id, nonce).doFinal(padded)
        return MAGIC + byteArrayOf(VERSION) + id.toByteArray().let { byteArrayOf(it.size.toByte()) + it } + nonce +
            sealed
    }

    sealed interface Opened {
        /** [logical] its name, as sealed; [plain] its content; [gen] the generation that sealed it. */
        class Open(val logical: String, val plain: ByteArray, val gen: Int) : Opened

        /** Sealed under a key this device doesn't hold: a newer generation, or another library's. */
        data object OtherKey : Opened

        data object Damaged : Opened
    }

    /**
     * Content that inflates past [most] is [Opened.Damaged], never inflated further: a removed
     * device could plant a small file that inflates to gigabytes, and the writer, whose signature
     * would refuse it, is known only from inside.
     */
    fun open(driveName: String, file: ByteArray, most: Long = FileKind.Copy.most): Opened {
        try {
            if (file.size < MAGIC.size + 2 || !file.copyOf(MAGIC.size).contentEquals(MAGIC) ||
                file[MAGIC.size] != VERSION
            ) {
                return Opened.Damaged
            }
            val idLength = file[MAGIC.size + 1].toInt()
            val idStart = MAGIC.size + 2
            val keyId = String(file, idStart, idLength)
            val generation = generations.firstOrNull { it.id == keyId } ?: return Opened.OtherKey
            val nonceStart = idStart + idLength
            val nonce = file.copyOfRange(nonceStart, nonceStart + NONCE_BYTES)
            val padded =
                ByteBuffer.wrap(
                    cipher(Cipher.DECRYPT_MODE, keyId, nonce).doFinal(
                        file,
                        nonceStart + NONCE_BYTES,
                        file.size - nonceStart - NONCE_BYTES,
                    ),
                )
            val length = padded.int
            if (length < 0 || length > padded.remaining()) return Opened.Damaged
            val unpacked = gunzip(padded.array(), padded.position(), length, most) ?: return Opened.Damaged
            val split = unpacked.indexOf(0)
            val logical = JSONObject(String(unpacked, 0, split)).getString("name")
            if (nameOf(logical) != driveName) return Opened.Damaged
            return Opened.Open(logical, unpacked.copyOfRange(split + 1, unpacked.size), generation.gen)
        } catch (_: AEADBadTagException) {
            return Opened.Damaged
        } catch (_: JSONException) {
            return Opened.Damaged
        } catch (_: java.io.IOException) {
            return Opened.Damaged
        } catch (_: java.nio.BufferUnderflowException) {
            return Opened.Damaged
        } catch (_: IndexOutOfBoundsException) {
            return Opened.Damaged
        }
    }

    private fun cipher(mode: Int, keyId: String, nonce: ByteArray) =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, sealKeys.getValue(keyId), GCMParameterSpec(TAG_BITS, nonce))
            updateAAD(MAGIC + byteArrayOf(VERSION) + keyId.toByteArray())
        }

    /** These keys and one generation more, random: a rotation's. */
    fun rotated(): DataKey = DataKey(generations + Generation(gen + 1, UUID.randomUUID().toString(), randomKey()))

    /** Whether this holds every generation [other] holds, alike. */
    fun holdsAllOf(other: DataKey): Boolean =
        other.generations.all { theirs ->
            generations.getOrNull(theirs.gen - 1)?.let { it.id == theirs.id && it.bytes.contentEquals(theirs.bytes) } ==
                true
        }

    /** Whether this and [other] hold the same generations, alike. */
    fun sameAs(other: DataKey): Boolean = gen == other.gen && holdsAllOf(other)

    /** The keys as a device keeps them (under its Keystore): each generation's number, ID and bytes. */
    fun encode(): String = generations.joinToString(";") { "${it.gen}:${it.id}:${b64(it.bytes)}" }

    companion object {
        /** A new data key, for a library's first device: generation 1 alone. */
        fun random(): DataKey = DataKey(listOf(Generation(1, UUID.randomUUID().toString(), randomKey())))

        /** Keys [encode] wrote; one written before generations (`<id>:<bytes>`) is generation 1. */
        fun decode(kept: String): DataKey =
            DataKey(
                kept.split(';').map { part ->
                    val fields = part.split(':')
                    if (fields.size == 2) {
                        Generation(1, fields[0], unb64(fields[1]))
                    } else {
                        Generation(fields[0].toInt(), fields[1], unb64(fields[2]))
                    }
                },
            )

        private fun randomKey() = ByteArray(KEY_BYTES).also(random::nextBytes)

        /** HKDF-SHA256 expand of [key], one block, for [label]. */
        private fun derive(key: ByteArray, label: String): ByteArray = hmac(key, label.toByteArray() + 1)

        private val random = SecureRandom()
        private val MAGIC = "LVSYNC".toByteArray()
        private val ITEM_MAGIC = "LVITEM".toByteArray()

        /** The app property every file but the keyring carries; see [tagOf]. */
        const val TAG = "t"
        private const val TAG_HEX = 16
        private const val ITEM_HEX = 32
        private const val VERSION: Byte = 1
        internal const val KEY_BYTES = 32
        private const val NONCE_BYTES = 12
        private const val TAG_BITS = 128
        private const val MIN_SIZE = 4096

        internal fun padTo(bytes: Int): Int = maxOf(MIN_SIZE, Integer.highestOneBit(maxOf(bytes - 1, 1)) shl 1)
    }
}

/**
 * The library's `keyring.json` in Drive's app data: every
 * generation of the data key, each wrapped by the key the user's passphrase derives, with
 * the scrypt parameters to derive it; from version 2, also one [members] box per member
 * device holding the current generation ([MemberBox]). Not secret on its own: a device with
 * the passphrase unwraps it to join; a member takes a new generation from its box.
 *
 * Version 1 holds generation 1 alone and no boxes, as builds before key rotation write it.
 */
class Keyring internal constructor(
    val version: Int,
    val salt: ByteArray,
    val logN: Int,
    /** Every generation, oldest first. */
    val keys: List<Wrapped>,
    /** One box per member device for the current generation; none in version 1. */
    val members: List<ByteArray>,
) {
    /** Generation [gen]'s key, named [keyId], wrapped by the passphrase key. */
    class Wrapped internal constructor(val gen: Int, val keyId: String, internal val wrapped: ByteArray)

    /** The library's ID: its first generation's key ID. */
    val libraryId: String get() = keys.first().keyId

    /** The current generation. */
    val current: Wrapped get() = keys.last()

    fun encode(): String =
        JSONObject()
            .put("format", FORMAT)
            .put("version", version)
            .put("readVersion", version)
            .put(
                "scrypt",
                JSONObject()
                    .put("salt", b64(salt))
                    .put("logN", logN)
                    .put("r", 8)
                    .put("p", 1),
            ).apply {
                if (version == 1) {
                    put("keyId", current.keyId).put("wrapped", b64(current.wrapped))
                } else {
                    put(
                        "keys",
                        JSONArray(
                            keys.map {
                                JSONObject().put("gen", it.gen).put("keyId", it.keyId).put("wrapped", b64(it.wrapped))
                            },
                        ),
                    )
                    put("members", JSONArray(members.map(::b64)))
                }
            }.toString(1)

    /** Whether [passphraseKey] was derived with this keyring's salt and cost, as its wrapping key would be. */
    fun wrappedWith(passphraseKey: BackupKey): Boolean =
        passphraseKey.salt.contentEquals(salt) && passphraseKey.logN == logN

    /** Every generation, or null when [passphraseKey] is not the one they were wrapped with (a wrong passphrase). */
    fun unwrap(passphraseKey: BackupKey): DataKey? =
        try {
            DataKey(
                keys.map {
                    val plain =
                        Cipher
                            .getInstance("AES/GCM/NoPadding")
                            .apply {
                                init(
                                    Cipher.DECRYPT_MODE,
                                    SecretKeySpec(passphraseKey.bytes, "AES"),
                                    GCMParameterSpec(TAG_BITS, it.wrapped.copyOf(NONCE_BYTES)),
                                )
                                updateAAD(aad(version, it.keyId, it.gen))
                            }.doFinal(it.wrapped, NONCE_BYTES, it.wrapped.size - NONCE_BYTES)
                    DataKey.Generation(it.gen, it.keyId, plain)
                },
            )
        } catch (_: AEADBadTagException) {
            null
        }

    /** What [decode] made of a file. */
    sealed interface Decoded {
        class Valid(val keyring: Keyring) : Decoded

        /** Made by a newer app, or damaged, as [refusal] says. */
        data class Invalid(val refusal: TurnOnRefusal) : Decoded
    }

    companion object {
        const val FORMAT = "lightview-keyring"

        /** Version 2 holds every generation and the members' boxes (key rotation). */
        const val VERSION = 2

        /** The file's name in app data: fixed, so a joining device finds it. */
        const val FILE = "keyring.json"

        /** A keyring is a few KB at most; one larger is damaged, and not read. */
        const val MOST = 64L shl 10

        /** The most generations and boxes a keyring holds; more is damaged. */
        private const val MOST_KEYS = 64

        /**
         * Wraps every generation of [key] with [passphraseKey], whose salt and cost the
         * keyring records, beside [members]' boxes. Version 1 (for a library not yet moved
         * on) holds generation 1 alone and no boxes.
         */
        fun wrap(
            key: DataKey,
            passphraseKey: BackupKey,
            members: List<ByteArray> = emptyList(),
            version: Int = VERSION,
        ): Keyring {
            require(version == VERSION || (key.gen == 1 && members.isEmpty())) { "Version 1 holds one key" }
            val keys =
                key.generations.map {
                    val nonce = ByteArray(NONCE_BYTES).also(SecureRandom()::nextBytes)
                    val sealed =
                        Cipher
                            .getInstance("AES/GCM/NoPadding")
                            .apply {
                                init(
                                    Cipher.ENCRYPT_MODE,
                                    SecretKeySpec(passphraseKey.bytes, "AES"),
                                    GCMParameterSpec(TAG_BITS, nonce),
                                )
                                updateAAD(aad(version, it.id, it.gen))
                            }.doFinal(it.bytes)
                    Wrapped(it.gen, it.id, nonce + sealed)
                }
            return Keyring(version, passphraseKey.salt, passphraseKey.logN, keys, members)
        }

        fun decode(text: String): Decoded =
            try {
                val root = JSONObject(text)
                if (root.optString("format") != FORMAT) {
                    DAMAGED
                } else {
                    when (DocumentVersion.of(root, VERSION, oldest = 1)) {
                        DocumentVersion.Readable -> valid(root.getJSONObject("scrypt"), root)
                        DocumentVersion.Newer -> Decoded.Invalid(TurnOnRefusal.NewerApp)
                        DocumentVersion.Older -> DAMAGED
                    }
                }
            } catch (_: JSONException) {
                DAMAGED
            } catch (_: IllegalArgumentException) {
                // Not base64.
                DAMAGED
            }

        private val DAMAGED = Decoded.Invalid(TurnOnRefusal.Damaged)

        /**
         * The keyring in [root], checked before anything uses it: scrypt's cost comes from
         * Drive, so only this app's own is accepted (an attacker's could ask for gigabytes);
         * generations run from 1 with none missing.
         */
        private fun valid(scrypt: JSONObject, root: JSONObject): Decoded {
            val version = root.getInt("version")
            val salt = unb64(scrypt.getString("salt"))
            val keys =
                if (version == 1) {
                    listOf(Wrapped(1, root.getString("keyId"), unb64(root.getString("wrapped"))))
                } else {
                    root.getJSONArray("keys").let { a ->
                        (0 until a.length()).map { i ->
                            a.getJSONObject(i).let {
                                Wrapped(it.getInt("gen"), it.getString("keyId"), unb64(it.getString("wrapped")))
                            }
                        }
                    }
                }
            val members =
                root.optJSONArray("members")?.let { a -> (0 until a.length()).map { unb64(a.getString(it)) } }.orEmpty()
            val ok =
                scrypt.getInt("logN") == BackupKey.LOG_N &&
                    scrypt.optInt("r", 8) == 8 &&
                    scrypt.optInt("p", 1) == 1 &&
                    salt.size == SALT_BYTES &&
                    keys.size in 1..MOST_KEYS &&
                    members.size <= MOST_KEYS &&
                    keys.map { it.gen } == (1..keys.size).toList() &&
                    keys.all {
                        it.wrapped.size == NONCE_BYTES + DataKey.KEY_BYTES + TAG_BITS / 8 && KEY_ID.matches(it.keyId)
                    }
            return if (ok) {
                Decoded.Valid(Keyring(version, salt, BackupKey.LOG_N, keys, members))
            } else {
                DAMAGED
            }
        }

        /** Version 1's wrap names the key; version 2's its generation too, so none is relabelled. */
        private fun aad(version: Int, keyId: String, gen: Int) =
            (if (version == 1) "lightview-keyring $keyId" else "lightview-keyring $keyId $gen").toByteArray()

        private const val SALT_BYTES = 16
        private val KEY_ID = Regex("[0-9a-f-]{36}")
        private const val NONCE_BYTES = 12
        private const val TAG_BITS = 128
    }
}

private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
    Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, "HmacSHA256"))
        doFinal(data)
    }

private fun gzip(bytes: ByteArray): ByteArray =
    java.io
        .ByteArrayOutputStream()
        .also { out -> GZIPOutputStream(out).use { it.write(bytes) } }
        .toByteArray()

private fun gunzip(bytes: ByteArray, offset: Int, length: Int, most: Long): ByteArray? {
    val limit = minOf(most, Int.MAX_VALUE - 1L).toInt()
    val plain = GZIPInputStream(bytes.inputStream(offset, length)).use { it.readBytesUpTo(limit + 1) }
    return plain.takeIf { it.size <= limit }
}

/** What [joinLibrary] made of this device's key and the library's keyring. */
sealed interface Joined {
    /**
     * The library's data key; [created] when this device started the library's data on
     * Drive. [passphraseKey] is the key the keyring is wrapped with (the library's salt):
     * the device keeps it, so later checks need no scrypt. [keyring] is its Drive file.
     */
    class Ready(val key: DataKey, val created: Boolean, val passphraseKey: BackupKey, val keyring: AppDataFile) : Joined

    /**
     * A passphrase is needed: to start the library's data when [libraryExists] is false
     * (this device has none set), or to open its keyring (none was given, or this device's
     * key is not the one it was wrapped with: the passphrase was changed elsewhere).
     */
    data class NeedsPassphrase(val libraryExists: Boolean) : Joined

    /** The passphrase given does not open the library's keyring. */
    data object WrongPassphrase : Joined

    /** The keyring was made by a newer app, or is damaged, as [refusal] says. */
    data class Invalid(val refusal: TurnOnRefusal) : Joined
}

enum class TurnOnRefusal { NewerApp, Damaged }

/**
 * Joins this device to the library's data in [data]: unwraps the keyring with [kept] (this
 * device's passphrase key) when it was wrapped with the same salt, else with the key
 * [passphrase] derives with the keyring's salt. A library with no keyring yet gets one: a
 * new data key, wrapped with [startWith], uploaded as [Keyring.FILE].
 *
 * Two devices starting a library at once each upload a keyring; both then follow the one
 * with the smallest key ID, and the other is deleted by the device that made it.
 *
 * @param startWith the key of a passphrase the user has been shown and can enter on
 *   another device; null when there is none, and then starting a library needs one first.
 * @throws in.onpy.lightview.engine.source.SourceException when Drive can't be reached.
 */
fun joinLibrary(data: AppData, kept: BackupKey?, passphrase: Passphrase?, startWith: BackupKey?): Joined {
    var keyrings = keyrings(data)
    if (keyrings.isEmpty()) {
        val passphraseKey = startWith ?: return Joined.NeedsPassphrase(libraryExists = false)
        val key = DataKey.random()
        val id = data.create(Keyring.FILE, Keyring.wrap(key, passphraseKey).encode().toByteArray())
        keyrings = keyrings(data)
        val ours = keyrings.firstOrNull { it.first.id == id }
        if (ours != null && ours == keyrings.first()) {
            return Joined.Ready(key, created = true, passphraseKey, ours.first)
        }
        // Another device started the library at the same moment, and its keyring wins.
        data.delete(id)
        keyrings = keyrings.filterNot { it.first.id == id }
    }
    val (file, decoded) = keyrings.first()
    val keyring =
        when (decoded) {
            is Keyring.Decoded.Invalid -> return Joined.Invalid(decoded.refusal)
            is Keyring.Decoded.Valid -> decoded.keyring
        }
    kept?.takeIf(keyring::wrappedWith)?.let { k ->
        keyring.unwrap(k)?.let { return Joined.Ready(it, created = false, k, file) }
    }
    val given = passphrase ?: return Joined.NeedsPassphrase(libraryExists = true)
    val derived = BackupKey.derive(given, keyring.salt, keyring.logN)
    return keyring.unwrap(derived)?.let { Joined.Ready(it, created = false, derived, file) } ?: Joined.WrongPassphrase
}

/**
 * The library's keyrings in [data] with what each holds, the one every device follows
 * first: valid ones by key ID, then damaged ones. Normally there is exactly one.
 */
private fun keyrings(data: AppData): List<Pair<AppDataFile, Keyring.Decoded>> =
    data
        .list(Keyring.FILE)
        .filter { it.name == Keyring.FILE }
        .map { it to readKeyring(data, it) }
        .sortedWith(
            compareBy({
                it.second !is Keyring.Decoded.Valid
            }, { (it.second as? Keyring.Decoded.Valid)?.keyring?.libraryId }),
        )

/** The keyring in [file], read and checked; Drive failures are [in.onpy.lightview.engine.source.SourceException]s. */
fun readKeyring(data: AppData, file: AppDataFile): Keyring.Decoded =
    data.read(file.id, Keyring.MOST)?.let { Keyring.decode(String(it)) }
        ?: Keyring.Decoded.Invalid(TurnOnRefusal.Damaged)

/** How the library's keyring stands to this device's passphrase key. */
enum class KeyringStanding {
    /** Wrapped with this device's key, and holding the library's data keys this device has. */
    InStep,

    /** Its salt and cost are this device's, but it doesn't open with this device's key: damaged or altered. */
    Damaged,

    /** It opens with this device's key and holds every generation this device has, and newer ones: take them. */
    Newer,

    /** It opens with this device's key but holds other data keys: the library's key was replaced. */
    OtherKey,

    /** Unchanged since this device last joined or wrapped it, but this device's passphrase changed since: wrap it again. */
    ChangedHere,

    /** Another device changed the passphrase: the user enters the new one here; never overwritten. */
    ChangedElsewhere,
}

/**
 * Judges [keyring] against [kept], this device's passphrase key, [joinedSalt], the
 * keyring's salt when this device last joined or wrapped it, and [joined], the library's
 * data keys as this device holds them. One salt per library: a device keeps the key derived
 * with the keyring's salt, so this needs no scrypt, only unwrapping, which also tells a
 * damaged keyring from one in step (the salt alone would not).
 */
fun standing(keyring: Keyring, kept: BackupKey, joinedSalt: ByteArray, joined: DataKey): KeyringStanding =
    when {
        keyring.wrappedWith(kept) -> {
            val inside = keyring.unwrap(kept)
            when {
                inside == null -> KeyringStanding.Damaged
                inside.sameAs(joined) -> KeyringStanding.InStep
                inside.gen > joined.gen && inside.holdsAllOf(joined) -> KeyringStanding.Newer
                else -> KeyringStanding.OtherKey
            }
        }

        keyring.salt.contentEquals(joinedSalt) -> {
            KeyringStanding.ChangedHere
        }

        else -> {
            KeyringStanding.ChangedElsewhere
        }
    }
