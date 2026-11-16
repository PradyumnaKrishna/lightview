// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.backup.BackupKey
import `in`.onpy.lightview.engine.backup.Passphrase
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.user.UserData
import org.json.JSONArray
import org.json.JSONObject
import java.time.Clock
import java.time.Duration
import java.util.Base64
import java.util.UUID

/**
 * What this device keeps of its place in the library (the Android engine keeps it under the
 * Keystore, in no-backup storage): every generation of the data key it holds ([key]), the
 * keyring's Drive file and its salt when this device last joined or wrapped it, and, once
 * the library signs, this device's own keys ([device]) and the stream it signed in as
 * ([signedIn]). [pending] is a rotation started here and not yet done. [adopting] is the
 * recovery key that came with the generation held and is not yet kept as this device's: it
 * is kept here in the same write as the generation, so a crash before the device keeps it
 * can't leave the keyring judged against the old one (and rotated back to it).
 */
data class Membership(
    val key: DataKey,
    val keyringFile: String,
    val salt: ByteArray,
    val device: DeviceKeys? = null,
    val signedIn: String? = null,
    val pending: Rotation? = null,
    val adopting: NewPassphrase? = null,
) {
    /** What this device signs with, once it has signed in; null before (nothing it writes is signed). */
    val signer: DeviceKeys? get() = device?.takeIf { signedIn != null }

    fun encode(): String =
        JSONObject()
            .put("dataKey", key.encode())
            .put("keyring", keyringFile)
            .put("salt", b64(salt))
            .apply {
                device?.let { put("device", it.encode()) }
                signedIn?.let { put("signedIn", it) }
                pending?.let { put("pending", it.toJson()) }
                adopting?.let { put("adopting", it.toJson()) }
            }.toString()

    companion object {
        /** What [encode] wrote; one kept before signing holds the data key, keyring file and salt alone. */
        fun decode(text: String): Membership =
            JSONObject(text).let {
                Membership(
                    DataKey.decode(it.getString("dataKey")),
                    it.getString("keyring"),
                    Base64.getDecoder().decode(it.getString("salt")),
                    it.optString("device").ifEmpty { null }?.let(DeviceKeys::decode),
                    it.optString("signedIn").ifEmpty { null },
                    it.optJSONObject("pending")?.let(Rotation::fromJson),
                    it.optJSONObject("adopting")?.let(NewPassphrase::fromJson),
                )
            }
    }
}

/**
 * A rotation of the data key started here: its new generation ([key]), the passphrase key
 * the keyring is wrapped with from then on (and the passphrase, when it was at hand, so the
 * other members can show it), and the devices [removed] by it. Kept before anything goes
 * to Drive, so a rotation cut short is finished, never half-made.
 */
class Rotation(val key: DataKey, val passphraseKey: BackupKey, val passphrase: Passphrase?, val removed: Set<String>) {
    internal fun toJson(): JSONObject =
        JSONObject()
            .put("dataKey", key.encode())
            .put("passphraseKey", b64(passphraseKey.encode()))
            .put("removed", JSONArray(removed.toList()))
            .apply { passphrase?.let { put("passphrase", it.text) } }

    internal companion object {
        fun fromJson(o: JSONObject): Rotation =
            Rotation(
                DataKey.decode(o.getString("dataKey")),
                BackupKey.decode(unb64(o.getString("passphraseKey"))),
                o.optString("passphrase").ifEmpty { null }?.let(Passphrase::parse),
                o.getJSONArray("removed").let { a -> (0 until a.length()).mapTo(mutableSetOf()) { a.getString(it) } },
            )
    }
}

/** A recovery key that came with a new generation: this device keeps it as its own. */
class NewPassphrase(val key: BackupKey, val passphrase: Passphrase?) {
    internal fun toJson(): JSONObject =
        JSONObject()
            .put("passphraseKey", b64(key.encode()))
            .apply { passphrase?.let { put("passphrase", it.text) } }

    internal companion object {
        fun fromJson(o: JSONObject): NewPassphrase =
            NewPassphrase(
                BackupKey.decode(unb64(o.getString("passphraseKey"))),
                o.optString("passphrase").ifEmpty { null }?.let(Passphrase::parse),
            )
    }
}

/** Why the keyring isn't in step with this device. */
enum class KeyProblem {
    /** The keyring is damaged, altered, or went back to an older state. */
    Damaged,

    /** The data key changed and this device has no box for it: the user enters the recovery key. Nothing syncs. */
    KeyChanged,

    /** Another device changed the passphrase: this one still shows and backs up with the old one. */
    PassphraseChanged,
}

/**
 * The library's members and its data key's generations: each
 * sync's check of the keyring ([check]), the move to keyring version 2 once every device in
 * use reads it, signing in (a device's earlier files signed, then its card), taking a new
 * generation from this device's box, and rotating the key ([remove], or a passphrase
 * changed here).
 *
 * [keep] stores a [Membership] on the phone; it is called before anything depending on it
 * goes to Drive. Failures to reach Drive are [SourceException]s; a rotation they cut short
 * is finished by the next [check].
 */
class Members(
    private val data: AppData,
    private val user: UserData,
    private val store: SyncStore,
    private val device: DeviceInfo,
    private val clock: Clock,
    private val keep: (Membership) -> Unit,
) {
    /**
     * What [check] found: the [membership] to sync with (kept already), and a [problem] when
     * the keyring isn't in step. With [KeyProblem.KeyChanged] nothing should be written: the
     * key held is no longer the library's.
     */
    data class Checked(val membership: Membership, val problem: KeyProblem? = null) {
        /**
         * The recovery key that came with the generation held, for the caller to keep as this
         * device's passphrase, then to call [adopted]; null when there is none to keep.
         */
        val newPassphrase: NewPassphrase? get() = membership.adopting
    }

    /** [membership] once its recovery key to adopt ([Membership.adopting]) is kept as this device's. */
    fun adopted(membership: Membership): Membership =
        if (membership.adopting == null) membership else membership.copy(adopting = null).also(keep)

    /**
     * Checks the keyring against [membership] and [kept], this device's passphrase key, as
     * every sync does first, and brings this device in step where it can: a rotation cut
     * short is finished; a library on keyring version 1 moves to version 2 once every device
     * in use reads it; a passphrase changed here wraps the keyring again (version 1) or
     * rotates the key (version 2); a newer generation is taken from this device's box; and,
     * on version 2, this device signs in once per stream.
     *
     * @param kept this device's passphrase key; a recovery key that came with the generation
     *   held and isn't kept yet ([Membership.adopting]) stands in for it.
     * @param keptPassphrase the passphrase, when it can be read now: sent to the other members with a rotation.
     * @throws SourceException when Drive can't be reached.
     */
    fun check(membership: Membership, kept: BackupKey?, keptPassphrase: () -> Passphrase?): Checked {
        membership.pending?.let { return finish(membership, it) }
        // Judged against the older key, the keyring would read as changed here, and be rotated back to it.
        val kept = membership.adopting?.key ?: kept
        val file = keyringFile(membership)
        val keyring =
            (readKeyring(data, file) as? Keyring.Decoded.Valid)?.keyring
                ?: return Checked(membership, KeyProblem.Damaged)
        val m = if (file.id == membership.keyringFile) membership else membership.copy(keyringFile = file.id).also(keep)
        // Back to version 1 once this device signs: put back, or altered.
        if (m.signedIn != null && keyring.version < Keyring.VERSION) return Checked(m, KeyProblem.Damaged)
        kept ?: return Checked(m, KeyProblem.PassphraseChanged)
        return when (standing(keyring, kept, m.salt, m.key)) {
            KeyringStanding.InStep -> {
                if (keyring.version >= Keyring.VERSION) {
                    signIn(m)
                } else if (mayMoveOn()) {
                    data.update(file.id, Keyring.wrap(m.key, kept).encode().toByteArray())
                    signIn(m)
                } else {
                    Checked(m)
                }
            }

            KeyringStanding.Newer -> {
                signIn(m.copy(key = keyring.unwrap(kept)!!).also(keep))
            }

            KeyringStanding.ChangedHere -> {
                if (keyring.version < Keyring.VERSION) {
                    // Before the library rotates keys: the same key, wrapped again.
                    data.update(file.id, Keyring.wrap(m.key, kept, version = keyring.version).encode().toByteArray())
                    Checked(m.copy(salt = kept.salt).also(keep))
                } else {
                    // Signed in first: wrapped again instead, the boxes members still offline need would go.
                    val signed = if (m.signer == null) signIn(m).membership else m
                    rotate(signed, kept, keptPassphrase(), removed = emptySet())
                }
            }

            KeyringStanding.ChangedElsewhere, KeyringStanding.OtherKey -> {
                when {
                    keyring.version < Keyring.VERSION -> {
                        Checked(
                            m,
                            KeyProblem.PassphraseChanged.takeIf { keyring.current.keyId == m.key.id }
                                ?: KeyProblem.KeyChanged,
                        )
                    }

                    // Never back to an older generation: a keyring put back, or altered.
                    keyring.current.gen < m.key.gen -> {
                        Checked(m, KeyProblem.Damaged)
                    }

                    keyring.current.keyId == m.key.id -> {
                        Checked(m, KeyProblem.PassphraseChanged)
                    }

                    else -> {
                        take(m, keyring) ?: Checked(m, KeyProblem.KeyChanged)
                    }
                }
            }

            KeyringStanding.Damaged -> {
                Checked(m, KeyProblem.Damaged)
            }
        }
    }

    /** Whether removing a device rotates the key (the library signs, and this device signed in); else it only tidies. */
    fun rotates(membership: Membership): Boolean = membership.signer != null

    /**
     * Removes device [stream] from the library, as the user asked. Once the library signs
     * ([rotates]), the key is rotated without it, under [recoveryKey], a new recovery key
     * (the removed device holds the old one), sent to the remaining members in their boxes;
     * its entry and copies are deleted. Before, only its entry and copies are deleted, and
     * [recoveryKey] is not asked for.
     *
     * A rotation still pending here is finished first: one built over it would undo it. When
     * it removed [stream] already (Remove asked again after its answer was lost), that is all.
     *
     * @throws SourceException when Drive can't be reached; a rotation begun is finished by the next [check].
     */
    fun remove(membership: Membership, stream: String, recoveryKey: NewPassphrase?): Checked {
        val pending = membership.pending
        val m =
            if (pending == null) {
                membership
            } else {
                val finished = finish(membership, pending)
                if (finished.problem != null || stream in pending.removed) return finished
                finished.membership
            }
        if (!rotates(m)) {
            DeviceEntries(data, m.key, user, store, device, clock).remove(stream)
            return Checked(m)
        }
        val new = requireNotNull(recoveryKey) { "Removing a device rotates the key under a new recovery key" }
        return rotate(m, new.key, new.passphrase, removed = setOf(stream))
    }

    /**
     * Rotates the data key: a new generation, wrapped with [passphraseKey] and boxed to every
     * member but [removed]. Kept as pending first, then finished ([finish]); never begun over
     * a rotation still pending.
     */
    private fun rotate(
        membership: Membership,
        passphraseKey: BackupKey,
        passphrase: Passphrase?,
        removed: Set<String>,
    ): Checked {
        check(membership.pending == null) { "A pending rotation is finished first" }
        val rotation = Rotation(membership.key.rotated(), passphraseKey, passphrase, removed)
        val pending = membership.copy(pending = rotation).also(keep)
        return finish(pending, rotation)
    }

    /**
     * Finishes [rotation], started from [membership]: the new generation's cards (this
     * device's and every remaining member's) go up first, then the keyring, unless another
     * device rotated since, when this rotation is given up ([giveUp]). The keyring is read
     * again just before it is written, so one another device wrote meanwhile is never
     * written over, and once after, so of two written at once the last stands. Only then
     * does this device seal under the new generation; the removed devices' entries and
     * copies, and every older card, go.
     */
    private fun finish(membership: Membership, rotation: Rotation): Checked {
        val signer = checkNotNull(membership.device) { "Only a device signed in rotates" }
        val stream = user.syncState().stream
        val file = keyringFile(membership)
        val read = data.read(file.id, Keyring.MOST)
        val keyring =
            (read?.let { Keyring.decode(String(it)) } as? Keyring.Decoded.Valid)?.keyring
                ?: return Checked(membership, KeyProblem.Damaged)
        val next = rotation.key
        val cards =
            (
                store
                    .roster(membership.key.gen)
                    .members
                    .filter { it.stream !in rotation.removed && it.stream != stream } +
                    Card(stream, next.gen, signer.signKey, signer.boxKey, stream)
            ).map { Card(it.stream, next.gen, it.signKey, it.boxKey, stream) }
        if (keyring.keys.none { it.keyId == next.id }) {
            if (keyring.current.keyId != membership.key.id) return giveUp(membership, next)
            val names = cards.mapTo(mutableSetOf()) { next.nameOf(it.logical.name) }
            // A card of these names sealed under another key is another rotation's to the same generation.
            val written = mutableMapOf<String, String>()
            for (card in data.list().filter { it.name in names }) {
                if (!sealedUnder(next, card)) return giveUp(membership, next)
                written[card.name] = card.id
            }
            for (card in cards) writeCard(next, card, signer, written[next.nameOf(card.logical.name)])
            val boxes =
                cards
                    .filter { it.stream != stream }
                    .map {
                        MemberGift(
                            stream,
                            it.stream,
                            next,
                            rotation.passphraseKey,
                            rotation.passphrase,
                            rotation.removed,
                        ).box(it, signer, next.id)
                    }
            // Drive has no conditional write: read again just before, and once after.
            if (!data.read(file.id, Keyring.MOST).contentEquals(read)) return giveUp(membership, next)
            data.update(file.id, Keyring.wrap(next, rotation.passphraseKey, boxes).encode().toByteArray())
            val now = (readKeyring(data, file) as? Keyring.Decoded.Valid)?.keyring
            if (now?.keys?.none { it.keyId == next.id } != false) return giveUp(membership, next)
        }
        // Committed: sealed under the new generation from here, the new recovery key kept with
        // it; still pending until the clean-up below is done, so a crash resumes it.
        val committed =
            membership
                .copy(
                    key = next,
                    salt = rotation.passphraseKey.salt,
                    adopting = NewPassphrase(rotation.passphraseKey, rotation.passphrase),
                ).also(keep)
        cards.forEach(store::sawCard)
        store.forgetCardsBefore(next.gen)
        rotation.removed.forEach { DeviceEntries(data, next, user, store, device, clock, signer).remove(it) }
        deleteCardsBefore(next)
        return Checked(committed.copy(pending = null).also(keep))
    }

    /**
     * Gives up a rotation to [next] another device's rotation overtook: only the cards this
     * one sealed go (files of the same names under the other's generation are its cards),
     * and the other's generation is taken as any other by the next [check].
     */
    private fun giveUp(membership: Membership, next: DataKey): Checked {
        val names =
            store
                .roster(membership.key.gen)
                .members
                .map { it.stream }
                .plus(user.syncState().stream)
                .mapTo(mutableSetOf()) { next.nameOf(Logical.card(it, next.gen).name) }
        deleteAll(data.list().filter { it.name in names && sealedUnder(next, it) })
        return Checked(membership.copy(pending = null).also(keep), KeyProblem.KeyChanged)
    }

    /** Whether card [file] was sealed under [key]'s newest generation (this device's rotation). */
    private fun sealedUnder(key: DataKey, file: AppDataFile): Boolean =
        data.read(file.id, FileKind.Card.most)?.let { key.open(file.name, it, FileKind.Card.most) }.let {
            it is DataKey.Opened.Open && it.gen == key.gen
        }

    /** Deletes every card sealed under a generation older than [key]'s newest: a rotation made them no one's. */
    private fun deleteCardsBefore(key: DataKey) {
        deleteAll(
            data.list().filter { file ->
                key.kindOf(file) == FileKind.Card &&
                    data
                        .read(file.id, FileKind.Card.most)
                        ?.let { key.open(file.name, it, FileKind.Card.most) }
                        .let { it is DataKey.Opened.Open && it.gen < key.gen }
            },
        )
    }

    /**
     * Takes the newer generation in [keyring] from this device's box: opened with this
     * device's box key, signed by a member this device knows that the rotation didn't remove,
     * holding exactly the keyring's generations (its passphrase key unwraps them alike) and
     * every one this device holds, and whose rotator has its own card at the new generation
     * while no card there is another key's ([agrees]). Null when no box does.
     */
    private fun take(membership: Membership, keyring: Keyring): Checked? {
        val own = membership.device ?: return null
        val roster = store.roster(membership.key.gen)
        val stream = user.syncState().stream
        for (box in keyring.members) {
            val gift = MemberGift.open(box, own, keyring.current.keyId, roster) ?: continue
            if (gift.by in gift.removed || stream in gift.removed) continue
            val inside = keyring.unwrap(gift.passphraseKey) ?: continue
            if (!inside.sameAs(gift.key) || !gift.key.holdsAllOf(membership.key)) continue
            if (!agrees(gift, roster.signKeyOf(gift.by)!!)) continue
            val taken =
                membership
                    .copy(
                        key = gift.key,
                        salt = keyring.salt,
                        adopting = NewPassphrase(gift.passphraseKey, gift.passphrase),
                    ).also(keep)
            return signIn(taken)
        }
        return null
    }

    /**
     * Whether the cards in Drive bear [gift]'s rotation out: the rotator's own card at the new
     * generation is there, opens under it, and is signed by itself with [signKey], the key the
     * roster knows it by; and no card is sealed under a key the gift doesn't hold (another
     * rotation's to the same generation). A device removed still holds the older generations
     * and its own signing key, so it can make a keyring and a box that pass every other check;
     * this refuses it while the cards of the rotation that removed it stand.
     */
    private fun agrees(gift: MemberGift, signKey: ByteArray): Boolean {
        val key = gift.key
        var rotator = false
        for (file in data.list()) {
            if (key.kindOf(file) != FileKind.Card) continue
            val bytes = data.read(file.id, FileKind.Card.most) ?: continue
            when (val opened = key.open(file.name, bytes, FileKind.Card.most)) {
                DataKey.Opened.OtherKey -> {
                    return false
                }

                DataKey.Opened.Damaged -> {}

                is DataKey.Opened.Open -> {
                    val card =
                        Logical
                            .parse(opened.logical)
                            ?.takeIf { it.kind == FileKind.Card }
                            ?.let { Card.decode(it, opened.plain) }
                    if (opened.gen == key.gen &&
                        card?.stream == gift.by &&
                        card.by == gift.by &&
                        card.signKey.contentEquals(signKey) &&
                        DeviceKeys.verifyFile(signKey, file, bytes)
                    ) {
                        rotator = true
                    }
                }
            }
        }
        return rotator
    }

    /**
     * Signs this device in on keyring version 2, once per stream: its keys made, its earlier
     * files still in Drive (batches, copies, indexes) signed in place, its entry written
     * signed, then its card, last, so a device that reads the card finds the rest signed.
     */
    private fun signIn(membership: Membership): Checked {
        var m = membership
        val signer = m.device ?: DeviceKeys.random().also { m = m.copy(device = it).also(keep) }
        val stream = user.syncState().stream.ifEmpty { UUID.randomUUID().toString().also(user::startSyncStream) }
        if (m.signedIn == stream) return Checked(m)
        val key = m.key
        val state = user.syncState()
        val own =
            (state.snapshot_seq until state.next_seq).associate {
                key.nameOf(Logical.ops(stream, it).name) to
                    FileKind.Ops
            } +
                store.ownEntry().kept?.copies.orEmpty().associate {
                    key.nameOf(Logical.copy(stream, it.seq).name) to FileKind.Copy
                } +
                store.packs().filter { it.name.stream == stream }.associate {
                    key.nameOf(Logical.index(stream, it.name.n).name) to FileKind.Index
                }
        val listing = data.list()
        for (file in listing) {
            val kind = own[file.name] ?: continue
            val bytes = data.read(file.id, kind.most) ?: continue
            val opened = key.open(file.name, bytes, kind.most) as? DataKey.Opened.Open ?: continue
            if (Logical.parse(opened.logical)?.stream != stream) continue
            data.setProperties(file.id, signer.signFile(file.name, bytes))
        }
        if (store.ownEntry().kept !=
            null
        ) {
            DeviceEntries(data, key, user, store, device, clock, signer).write(force = true)
        }
        val card = Card(stream, key.gen, signer.signKey, signer.boxKey, stream)
        writeCard(key, card, signer, listing.firstOrNull { it.name == key.nameOf(card.logical.name) }?.id)
        store.sawCard(card)
        return Checked(m.copy(signedIn = stream).also(keep))
    }

    /** Writes [card] under [key], signed by [signer], over Drive file [existing] when given. */
    private fun writeCard(key: DataKey, card: Card, signer: DeviceKeys, existing: String?) {
        val logical = card.logical
        val name = key.nameOf(logical.name)
        val sealed = key.seal(logical.name, card.encode())
        val signature = signer.signFile(name, sealed)
        if (existing != null) {
            data.update(existing, sealed, signature)
        } else {
            data.create(name, sealed, key.propertiesOf(FileKind.Card, name) + signature)
        }
    }

    /**
     * Whether the library may move to keyring version 2: this device has read every entry
     * once (a sync finished reading), every device seen in the last [OLD_BUILD_WINDOW] wrote
     * a sealed entry saying its build reads it, and no entry is unreadable (what it says
     * can't be known).
     */
    private fun mayMoveOn(): Boolean {
        val now = clock.instant()
        return user.syncState().page_token != null &&
            !store.anyUnreadable() &&
            store
                .peers()
                .filter { Duration.between(it.lastSeen, now) < OLD_BUILD_WINDOW }
                .all { it.sealed && (it.entry?.keyring ?: 1) >= Keyring.VERSION }
    }

    private fun deleteAll(files: List<AppDataFile>) {
        files.forEach {
            try {
                data.delete(it.id)
            } catch (e: SourceException) {
                if (e.error != SourceError.NotFound) throw e
            }
        }
    }

    /** The keyring's file: the one joined, or found again when it was replaced. */
    private fun keyringFile(membership: Membership): AppDataFile =
        data.file(membership.keyringFile)
            ?: data.list(Keyring.FILE).firstOrNull { it.name == Keyring.FILE }
            ?: throw SourceException(SourceError.NotFound, "The library's keyring is gone from Drive")

    companion object {
        /** A device of an older build not seen for this long no longer holds back the move to keyring version 2. */
        val OLD_BUILD_WINDOW: Duration = Duration.ofDays(30)
    }
}
