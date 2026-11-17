// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.backup.BackupKey
import `in`.onpy.lightview.engine.backup.Passphrase
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.user.UserData
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

interface LocalKeys {
    fun membership(): Membership?

    /** Called before anything that depends on it goes to Drive. */
    fun keep(membership: Membership)

    fun passphraseKey(): BackupKey?

    /** Null when unknown or locked. */
    fun passphrase(): Passphrase?

    /** Whether the user was shown the kept passphrase, without reading it. */
    fun passphraseKnown(): Boolean

    fun adopt(recovery: NewPassphrase)
}

/**
 * The pipeline's Keys stage: joins the library, takes the head key epoch, and publishes the
 * user's key intents ([KeyIntents]) as epochs.
 *
 * Each run, in order:
 * 1. A turn-on intent joins (or starts) the library with the recovery key given or kept.
 * 2. Before the library has epochs, the keyring is checked as builds before epochs did
 *    ([legacy]), and the library moves to epochs once every device in use reads them: the
 *    genesis, made alike by every device ([Epoch.genesis]).
 * 3. With epochs: the head is computed ([EpochTree]) and taken (its key from this device's
 *    box, or the recovery key), this device signs in (its card at the head, its earlier
 *    files signed), and each key intent not yet done in the head's chain is published as one
 *    epoch on the head; an epoch of this device's that lost a fork is published again on
 *    the winner, under the same recovery key. Nothing in Drive is ever rewritten: an intent
 *    is done when the head's chain shows it, whoever's epoch did it.
 * 4. The head's recovery key is kept as this device's, unless one the user was shown is
 *    still to be published; superseded epochs and cards go after [GRACE].
 *
 * Failures to reach Drive are [SourceException]s; what was done before one stays done, and
 * every step is safe to repeat.
 *
 * @param derive derives a passphrase's key with a salt (scrypt; seconds on a phone).
 */
class Keys(
    private val data: AppData,
    private val user: UserData,
    private val store: SyncStore,
    private val device: () -> DeviceInfo,
    private val clock: Clock,
    private val local: LocalKeys,
    private val intents: KeyIntents,
    private val derive: (Passphrase, ByteArray) -> BackupKey = { p, salt -> BackupKey.derive(p, salt) },
) {
    /**
     * What a run left: this device's [membership] (null when sync is off), the [problem] that
     * keeps it from syncing as it should ([SyncProblem.KeyChanged]: nothing may be written),
     * and how turning on settled when it was asked ([turnOn]).
     */
    data class Report(val membership: Membership?, val problem: SyncProblem?, val turnOn: Unlock.State?)

    /** Files under [Epoch.PREFIX] that aren't an epoch or a card: not read again in this process. */
    private val refused = mutableSetOf<String>()

    /**
     * One run of the stage.
     *
     * @param join whether a turn-on intent is tried: false while the user is still to give
     *   a recovery key the last try asked for.
     * @throws SourceException when Drive can't be reached for now.
     */
    fun run(join: Boolean = true): Report {
        var m = local.membership()
        val pending = intents.pending()
        var turnOn: Unlock.State? = null
        pending.filterIsInstance<KeyIntent.TurnOn>().lastOrNull()?.takeIf { join }?.let { intent ->
            val joining = join(m, intent.passphrase)
            turnOn = joining.state
            when (joining.state) {
                is Unlock.State.On -> {
                    m = joining.membership
                    intents.satisfied(intent.id)
                }

                is Unlock.State.NeedsKey -> {
                    intents.failed(intent.id, SyncProblem.KeyChanged)
                }

                // Refused or failed for good: nothing to try again.
                else -> {
                    intents.satisfied(intent.id)
                }
            }
        }
        val joined = m ?: return Report(null, null, turnOn)
        val wanted = pending.filterNot { it is KeyIntent.TurnOn }
        val (after, problem) = if (joined.head == null) legacy(joined, wanted) else epochs(joined, wanted)
        return Report(after, problem, turnOn)
    }

    /**
     * The members at this device's head, as they were last read (no I/O), whom what others
     * wrote is checked against; before epochs, keyring version 2's cards, or null when
     * nothing is signed.
     */
    fun roster(membership: Membership): Roster? {
        val head = membership.head ?: return membership.signer?.let { store.legacyRoster() }
        val view = view()
        val epoch = view.epochs[head] ?: return Roster(emptyMap())
        return Roster(tree(view, head).roster(epoch).mapValues { it.value.signKey })
    }

    private class Joining(val membership: Membership?, val state: Unlock.State)

    /** Joins (or starts) the library with [given], or the recovery key kept here; [m] stays unless it opens. */
    private fun join(m: Membership?, given: Passphrase?): Joining {
        val kept = local.passphraseKey()
        val tried = given ?: local.passphrase()
        return try {
            if (data.list(Epoch.PREFIX).any { Epoch.isEpoch(it.name) }) {
                joinEpochs(m, kept, tried, typed = given != null)
            } else {
                joinKeyring(m, kept, tried, typed = given != null)
            }
        } catch (e: SourceException) {
            if (e.error == SourceError.Offline || e.error == SourceError.RateLimited) throw e
            Joining(null, Unlock.State.Failed(e.error))
        }
    }

    /** Joins a library before epochs through its keyring, or starts one ([joinLibrary]). */
    private fun joinKeyring(m: Membership?, kept: BackupKey?, tried: Passphrase?, typed: Boolean): Joining =
        when (
            val joined =
                joinLibrary(
                    data,
                    kept,
                    tried,
                    startWith = kept?.takeIf { local.passphraseKnown() },
                    derive,
                )
        ) {
            is Joined.Ready -> {
                // Opened with a passphrase, not with the key kept here: it becomes this device's.
                if (tried != null && (kept == null || !joined.passphraseKey.sameAs(kept))) {
                    local.adopt(NewPassphrase(joined.passphraseKey, tried))
                }
                started(joined.key.libraryId)
                val same = m?.takeIf { it.key.libraryId == joined.key.libraryId }
                val membership =
                    Membership(
                        key = same?.key?.let { joined.key.plus(it) } ?: joined.key,
                        device = m?.device,
                        signedIn = same?.signedIn,
                        keyringFile = joined.keyring.id,
                        salt = joined.passphraseKey.salt,
                    ).also(local::keep)
                Joining(membership, Unlock.State.On(joined.created))
            }

            is Joined.NeedsPassphrase -> {
                Joining(null, Unlock.State.NeedsKey(joined.libraryExists, wrong = false))
            }

            Joined.WrongPassphrase -> {
                Joining(null, Unlock.State.NeedsKey(libraryExists = true, wrong = typed))
            }

            is Joined.Invalid -> {
                Joining(null, Unlock.State.Refused(joined.refusal))
            }
        }

    /**
     * Joins a library on epochs: finds an epoch [kept] or [tried] opens (the newest first,
     * deriving a key for at most [MOST_DERIVED] salts), trusts it as written by a holder of
     * the recovery key, follows the tree from the oldest of its parents to the head, and
     * takes the head's keys with the recovery key.
     */
    private fun joinEpochs(m: Membership?, kept: BackupKey?, tried: Passphrase?, typed: Boolean): Joining {
        val view = refresh(null)
        val epochs = view.epochs.values
        // Epochs nothing builds on first: the head is one, and today's recovery key opens it.
        val ordered = epochs.sortedBy { e -> epochs.any { it.parent == e.id } }
        var start: Pair<Epoch, NewPassphrase>? =
            kept?.let { k ->
                ordered.firstOrNull { it.keys(k) != null }?.let {
                    it to
                        NewPassphrase(k, local.passphrase())
                }
            }
        if (start == null && tried != null) {
            for (salt in ordered.map { it.salt }.distinctBy { b64(it) }.take(MOST_DERIVED)) {
                val k = derive(tried, salt)
                start = ordered.firstOrNull { it.keys(k) != null }?.let { it to NewPassphrase(k, tried) } ?: continue
                break
            }
        }
        val (epoch, recovery) =
            start
                ?: return Joining(null, Unlock.State.NeedsKey(libraryExists = true, wrong = typed))
        val keys = epoch.keys(recovery.key)!!
        val same = m?.takeIf { it.key.libraryId == keys.libraryId }
        val provisional =
            Membership(
                key = same?.key?.let { keys.plus(it) } ?: keys,
                device = m?.device ?: DeviceKeys.random(),
                signedIn = same?.signedIn,
                head = epoch.id,
                headAt = clock.instant(),
                recovery = recovery,
            )
        val (joined, _) =
            follow(provisional, emptyList(), tried)
                ?: return Joining(null, Unlock.State.NeedsKey(libraryExists = true, wrong = typed))
        started(joined.key.libraryId)
        local.keep(joined)
        joined.recovery?.let { r -> if (kept == null || !kept.sameAs(r.key)) local.adopt(r) }
        return Joining(joined, Unlock.State.On(created = false))
    }

    /**
     * A sync state built against another library starts afresh and its old entry goes; only
     * tidying: an entry left behind does no harm.
     */
    private fun started(libraryId: String) {
        user.joinedLibrary(libraryId)?.let {
            try {
                data.delete(it)
            } catch (_: SourceException) {
            }
        }
    }

    // Before epochs.

    /**
     * The keyring checked as builds before epochs did: in step; a newer generation another
     * build added, taken; this device's passphrase changed here (a key intent), the keyring
     * wrapped again (the one write in place left, before epochs); or changed elsewhere, which
     * the user settles. Removing a device only tidies it. Once in step and every device in
     * use reads epochs ([mayMoveOn]), the library moves to them.
     */
    private fun legacy(m0: Membership, wanted: List<KeyIntent>): Pair<Membership, SyncProblem?> {
        var m = m0
        // Another device moved the library to epochs: joined with the key kept here.
        if (data.list(Epoch.PREFIX).any { Epoch.isEpoch(it.name) }) {
            val joined = joinEpochs(m, local.passphraseKey(), local.passphrase(), typed = false).membership
            return joined?.let { epochs(it, wanted) } ?: (m to SyncProblem.PassphraseChanged)
        }
        val file =
            m.keyringFile?.let(data::file)
                ?: data.list(Keyring.FILE).firstOrNull { it.name == Keyring.FILE }
                ?: throw SourceException(SourceError.NotFound, "The library's keyring is gone from Drive")
        var keyring = (readKeyring(data, file) as? Keyring.Decoded.Valid)?.keyring ?: return m to SyncProblem.Damaged(1)
        if (file.id != m.keyringFile) m = m.copy(keyringFile = file.id).also(local::keep)
        val kept = local.passphraseKey() ?: return m to SyncProblem.PassphraseChanged
        val problem =
            when (standing(keyring, kept, m.salt ?: keyring.salt, m.key)) {
                KeyringStanding.InStep -> {
                    null
                }

                KeyringStanding.Newer -> {
                    m = m.copy(key = keyring.unwrap(kept)!!.plus(m.key)).also(local::keep)
                    null
                }

                KeyringStanding.ChangedHere -> {
                    // The genesis below is made from the keyring as it now is in Drive, wrapped with the new key.
                    keyring = Keyring.wrap(m.key, kept, version = keyring.version)
                    data.update(file.id, keyring.encode().toByteArray())
                    m = m.copy(salt = kept.salt).also(local::keep)
                    null
                }

                KeyringStanding.ChangedElsewhere, KeyringStanding.OtherKey -> {
                    if (keyring.current.keyId == m.key.id) SyncProblem.PassphraseChanged else SyncProblem.KeyChanged
                }

                KeyringStanding.Damaged -> {
                    SyncProblem.Damaged(1)
                }
            }
        if (problem == null && mayMoveOn()) return genesis(m, keyring, kept, wanted)
        for (intent in wanted) {
            when (intent) {
                // Before epochs a removal only tidies: the removed device keeps the key it holds.
                is KeyIntent.Remove -> {
                    tidy(m, intent.stream)
                    intents.satisfied(intent.id)
                }

                // The keyring is wrapped with this device's key, the new one, once in step.
                is KeyIntent.ChangeKey -> {
                    if (problem == null) intents.satisfied(intent.id) else intents.failed(intent.id, problem)
                }

                is KeyIntent.TurnOn -> {}
            }
        }
        return m to problem
    }

    /**
     * Moves the library to epochs: the genesis made from [keyring], the same file on every
     * device ([Epoch.genesis]), uploaded unless it is there already; the keyring is never
     * written again.
     */
    private fun genesis(
        m: Membership,
        keyring: Keyring,
        kept: BackupKey,
        wanted: List<KeyIntent>,
    ): Pair<Membership, SyncProblem?> {
        val keys = keyring.unwrap(kept)!!
        val genesis = Epoch.genesis(keys, kept)
        if (data.list(Epoch.PREFIX).none { it.name == genesis.name }) data.create(genesis.name, genesis.bytes)
        val moved =
            m
                .copy(
                    key = keys.plus(m.key).current(genesis.keyId),
                    keyringFile = null,
                    salt = null,
                    head = genesis.id,
                    headAt = clock.instant(),
                    recovery = NewPassphrase(kept, local.passphrase()),
                ).also(local::keep)
        return epochs(moved, wanted)
    }

    /**
     * Whether the library may move to epochs: this device has read every entry once (a sync
     * finished reading), every device seen in the last [GRACE] wrote a sealed entry saying
     * its build reads them, and no entry is unreadable (what it says can't be known).
     */
    private fun mayMoveOn(): Boolean {
        val now = clock.instant()
        return user.syncState().page_token != null &&
            !store.anyUnreadable() &&
            store
                .peers()
                .filter { Duration.between(it.lastSeen, now) < GRACE }
                .all { it.sealed && (it.entry?.keyring ?: 1) >= Keyring.READS }
    }

    // On epochs.

    /** What publishing must bring about: these members [removed], under [recovery]. */
    private class Plan(val removed: Set<String>, val recovery: NewPassphrase)

    private fun epochs(m0: Membership, wanted: List<KeyIntent>): Pair<Membership, SyncProblem?> {
        val stream = ownStream()
        // Removing a device with no new key (asked before the library had epochs) only tidies.
        val keyed =
            wanted.filter {
                if (it is KeyIntent.Remove && it.newRecoveryKey == null) {
                    tidy(m0, it.stream)
                    intents.satisfied(it.id)
                    false
                } else {
                    true
                }
            }
        var view = refresh(m0.key)
        if (m0.head !in view.epochs) {
            // Within the grace period nothing deletes the head: the epochs went back.
            if (m0.headAt?.let { Duration.between(it, clock.instant()) < GRACE } != false) {
                return m0 to SyncProblem.Damaged(1)
            }
            // Away for longer: joined again with the recovery key kept here.
            val again = joinEpochs(m0, m0.recovery?.key ?: local.passphraseKey(), null, typed = false).membership
            return again?.let { epochs(it, wanted) } ?: (m0 to SyncProblem.KeyChanged)
        }
        var (m, tree) = follow(m0, keyed, null) ?: return m0 to keyChanged(keyed)
        m = finishPending(m, tree)
        m = signIn(m, tree, stream)
        tree = tree(view(), m.head!!)
        var tries = 0
        while (tries++ < MOST_TRIES) {
            val plan = plan(m, tree, keyed, stream) ?: break
            m = publish(m, tree, plan, stream)
            val followed = follow(m, keyed, null) ?: return m to keyChanged(keyed)
            m = signIn(followed.first, followed.second, stream)
            tree = tree(view(), m.head!!)
        }
        val waiting = settle(m, tree, keyed)
        adopt(m, waiting)
        view = view()
        collect(view, tree)
        m = prune(m, tree, view)
        return m to null
    }

    /** This device can't take the head: nothing is written under the key it holds, and [wanted] wait. */
    private fun keyChanged(wanted: List<KeyIntent>): SyncProblem =
        SyncProblem.KeyChanged.also { problem -> wanted.forEach { intents.failed(it.id, problem) } }

    /**
     * Follows the head from [m]'s: reads what is new, computes the head and takes it, again
     * while that brings keys that open more cards. Null when this device can't take the head
     * (it was removed, or the recovery key changed while it was away).
     */
    private fun follow(m: Membership, wanted: List<KeyIntent>, passphrase: Passphrase?): Pair<Membership, EpochTree>? {
        var at = m
        repeat(MOST_TRIES) {
            val tree = tree(refresh(at.key), at.head!!)
            val taken = take(at, tree, wanted, passphrase) ?: return null
            if (taken === at) {
                if (at !== m) local.keep(at)
                return at to tree
            }
            at = taken
        }
        if (at !== m) local.keep(at)
        return at to tree(view(), at.head!!)
    }

    private fun take(m: Membership, tree: EpochTree, wanted: List<KeyIntent>, passphrase: Passphrase?): Membership? {
        val head = tree.head
        if (head.id == m.head && m.key.id == head.keyId) return m
        val recovery =
            m.device?.let(head::open)
                ?: (
                    listOfNotNull(m.recovery) + m.authored.map { it.recovery } + wanted.mapNotNull(::keyOf) +
                        listOfNotNull(local.passphraseKey()?.let { NewPassphrase(it, null) })
                ).firstOrNull { head.wrappedWith(it.key) && head.keys(it.key) != null }
                ?: passphrase?.let { NewPassphrase(derive(it, head.salt), it) }?.takeIf { head.keys(it.key) != null }
                ?: return null
        val keys = head.keys(recovery.key) ?: return null
        val text = recovery.passphrase ?: m.recovery?.takeIf { it.key.sameAs(recovery.key) }?.passphrase
        return m.copy(
            key = keys.plus(m.key),
            head = head.id,
            headAt = if (head.id == m.head) m.headAt else clock.instant(),
            recovery = NewPassphrase(recovery.key, text),
        )
    }

    /** Its card goes last, so a device that reads the card finds the rest signed. */
    private fun signIn(m0: Membership, tree: EpochTree, stream: String): Membership {
        var m = m0
        val signer = m.device ?: DeviceKeys.random().also { m = m.copy(device = it).also(local::keep) }
        if (m.signedIn != stream) {
            signEarlier(m.key, signer, stream, m.head)
            m = m.copy(signedIn = stream).also(local::keep)
        }
        val head = tree.head
        if (stream !in tree.roster(head)) {
            val id = EpochCard.write(data, m.key, head, stream, signer)
            store.sawEpochCard(id, head.id, Member(stream, signer.signKey, signer.boxKey))
        }
        return m
    }

    private fun signEarlier(key: DataKey, signer: DeviceKeys, stream: String, head: String?) {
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
        if (own.isNotEmpty()) {
            for (file in data.list()) {
                val kind = own[file.name] ?: continue
                val bytes = data.read(file.id, kind.most) ?: continue
                val opened = key.open(file.name, bytes, kind.most) as? DataKey.Opened.Open ?: continue
                if (Logical.parse(opened.logical)?.stream != stream) continue
                data.setProperties(file.id, signer.signFile(file.name, bytes))
            }
        }
        if (store.ownEntry().kept != null) {
            DeviceEntries(data, key, user, store, device(), clock, signer, head).write(force = true)
        }
    }

    /**
     * What is left to publish on [tree]'s head, or null when nothing is: the user's key
     * intents not yet done in the head's chain; removals of this device's that lost a fork;
     * and keys this device holds that the head lacks (it sealed under a head that lost a
     * fork, or published one that did), so every member can open what was sealed under
     * them. Every stream a pending removal names is left out, whatever the epoch is for, so
     * no device being removed is given a new key; the recovery key is the newest the user
     * was shown, or, for a lost removal, the one it was made under (never one a member being
     * removed holds), else the head's.
     */
    private fun plan(m: Membership, tree: EpochTree, wanted: List<KeyIntent>, stream: String): Plan? {
        val head = tree.head
        val roster = tree.roster(head).keys
        val open = wanted.filterNot { done(it, tree, wanted) }
        val lost =
            m.authored.filter { a -> tree.chain.none { it.id == a.epoch } && (a.removed intersect roster).isNotEmpty() }
        val missing = m.key.generations.any { it.id !in head.keyIds }
        if (open.isEmpty() && lost.isEmpty() && !missing) return null
        val removed =
            (wanted.filterIsInstance<KeyIntent.Remove>().map { it.stream } + lost.flatMap { it.removed })
                .filter { it in roster && it != stream }
                .toSet()
        val recovery =
            open.mapNotNull(::keyOf).lastOrNull()
                ?: lost.lastOrNull { (it.removed intersect roster).isNotEmpty() }?.recovery
                ?: m.recovery
                ?: return null
        return Plan(removed, recovery)
    }

    /** Kept first, with its key and as pending, so a crash after the upload loses neither. */
    private fun publish(m: Membership, tree: EpochTree, plan: Plan, stream: String): Membership {
        val head = tree.head
        val next = m.key.rotated()
        val members = tree.roster(head).values.filter { it.stream !in plan.removed }
        val epoch = Epoch.make(head, stream, m.device!!, next, plan.recovery, plan.removed, members)
        val kept =
            m
                .copy(
                    key = next.current(m.key.id),
                    pending = epoch.bytes,
                    authored = m.authored + Authored(epoch.id, next.id, plan.removed, plan.recovery),
                ).also(local::keep)
        data.create(epoch.name, epoch.bytes)
        return kept.copy(pending = null).also(local::keep)
    }

    /**
     * Uploaded again while it still builds on the head (the same bytes, so the same file), or given
     * up once the head moved on.
     */
    private fun finishPending(m: Membership, tree: EpochTree): Membership {
        val bytes = m.pending ?: return m
        val epoch = Epoch.parse(Epoch.PREFIX + Epoch.sha256(bytes), bytes)
        return when {
            epoch == null || epoch.id in store.epochs() -> {
                m.copy(pending = null)
            }

            epoch.parent == tree.head.id -> {
                data.create(epoch.name, epoch.bytes)
                m.copy(pending = null)
            }

            else -> {
                m.copy(pending = null, authored = m.authored.filterNot { it.epoch == epoch.id })
            }
        }.also(local::keep)
    }

    private fun keyOf(intent: KeyIntent): NewPassphrase? =
        when (intent) {
            is KeyIntent.Remove -> intent.newRecoveryKey
            is KeyIntent.ChangeKey -> intent.newRecoveryKey
            is KeyIntent.TurnOn -> null
        }

    /**
     * Whether [intent] holds in [tree]'s chain: an epoch there is wrapped with its recovery
     * key, or with that of an intent asked after it on this device (whose key superseded
     * it); a removal also holds once the device is no member and an epoch there removed it.
     */
    private fun done(intent: KeyIntent, tree: EpochTree, wanted: List<KeyIntent>): Boolean {
        fun published(key: NewPassphrase?) = key != null && tree.chain.any { it.wrappedWith(key.key) }
        if (wanted.any { it.id >= intent.id && published(keyOf(it)) }) return true
        return intent is KeyIntent.Remove &&
            intent.stream !in tree.roster(tree.head) &&
            tree.chain.any { intent.stream in it.removed }
    }

    /**
     * Marks each intent done in [tree]'s chain as satisfied (a removed device's entry and
     * copies deleted first); the others stay, to be published again. Returns those.
     */
    private fun settle(m: Membership, tree: EpochTree, wanted: List<KeyIntent>): List<KeyIntent> =
        wanted.filter { intent ->
            if (!done(intent, tree, wanted)) return@filter true
            if (intent is KeyIntent.Remove) tidy(m, intent.stream)
            intents.satisfied(intent.id)
            false
        }

    private fun tidy(m: Membership, stream: String) {
        if (stream == user.syncState().stream) return
        DeviceEntries(data, m.key, user, store, device(), clock, m.signer, m.head).remove(stream)
    }

    /**
     * Keeps the head's recovery key as this device's, with its passphrase when known: never
     * while a key the user was shown here waits to be published ([waiting]), and again
     * while the passphrase couldn't be kept (the phone was locked).
     */
    private fun adopt(m: Membership, waiting: List<KeyIntent>) {
        val recovery = m.recovery ?: return
        if (waiting.any { keyOf(it) != null }) return
        val kept = local.passphraseKey()
        if (kept == null || !kept.sameAs(recovery.key) || (recovery.passphrase != null && !local.passphraseKnown())) {
            local.adopt(recovery)
        }
    }

    /** A device away for longer than [GRACE] joins again with its recovery key. */
    private fun collect(view: View, tree: EpochTree) {
        val now = clock.instant()
        val chain = tree.chain
        val next = chain.zipWithNext().associate { (child, parent) -> parent.id to child.id }
        for (epoch in view.epochs.values) {
            if (epoch.id == tree.head.id) continue
            val since =
                if (chain.any { it.id == epoch.id }) {
                    next[epoch.id]?.let(view.firstSeen::get)
                } else {
                    view.firstSeen[epoch.id]
                } ?: continue
            if (Duration.between(since, now) < GRACE) continue
            (view.files[epoch.id].orEmpty() + view.cardFiles[epoch.id].orEmpty()).forEach(::delete)
            store.forgetEpoch(epoch.id)
        }
    }

    private fun prune(m: Membership, tree: EpochTree, view: View): Membership {
        val now = clock.instant()
        val roster = tree.roster(tree.head).keys
        val kept =
            m.authored.filter { a ->
                val needed = (a.removed intersect roster).isNotEmpty() || a.keyId !in tree.head.keyIds
                val seen = view.firstSeen[a.epoch]
                val settled = seen == null || Duration.between(seen, now) >= GRACE
                !(settled && (!needed || tree.chain.any { it.id == a.epoch }))
            }
        return if (kept.size == m.authored.size) m else m.copy(authored = kept).also(local::keep)
    }

    private fun delete(fileId: String) {
        try {
            data.delete(fileId)
        } catch (e: SourceException) {
            if (e.error != SourceError.NotFound) throw e
        }
    }

    private fun ownStream(): String =
        user.syncState().stream.ifEmpty { UUID.randomUUID().toString().also(user::startSyncStream) }

    // What this device knows of the epochs in Drive.

    /** The epochs and members' cards read, with their Drive files and when each epoch was first seen. */
    private class View(
        val epochs: Map<String, Epoch>,
        val cards: Map<String, List<Member>>,
        val firstSeen: Map<String, Instant>,
        val files: Map<String, List<String>>,
        val cardFiles: Map<String, List<String>>,
    )

    /**
     * Lists the epochs and cards in Drive and reads what is new: every epoch (each read once),
     * and the cards [key] opens (each kept once checked). What is gone from Drive is
     * forgotten.
     */
    private fun refresh(key: DataKey?): View {
        listed = data.list(Epoch.PREFIX)
        val now = clock.instant()
        val known = store.epochs()
        val epochFiles = listed.filter { Epoch.isEpoch(it.name) }
        val present = epochFiles.mapTo(mutableSetOf()) { it.name.removePrefix(Epoch.PREFIX) }
        known.keys.filterNot { it in present }.forEach(store::forgetEpoch)
        for (file in epochFiles) {
            if (file.name.removePrefix(Epoch.PREFIX) in known || file.id in refused) continue
            val epoch = data.read(file.id, Epoch.MOST)?.let { Epoch.parse(file.name, it) }
            if (epoch == null) refused += file.id else store.sawEpoch(epoch, file.id, now)
        }
        val epochs = parsed()
        val cardFiles = listed.filter { EpochCard.epochOf(it.name) != null }
        val knownCards = store.epochCards().mapTo(mutableSetOf()) { it.fileId }
        val listedCards = cardFiles.mapTo(mutableSetOf()) { it.id }
        knownCards.filterNot { it in listedCards }.forEach(store::forgetEpochCard)
        if (key != null) {
            for (file in cardFiles) {
                if (file.id in knownCards || file.id in refused) continue
                val epoch = epochs[EpochCard.epochOf(file.name)] ?: continue
                // Sealed under a key not held yet: read once it is.
                if (!key.holds(epoch.keyId)) continue
                val member = data.read(file.id, EpochCard.MOST)?.let { EpochCard.read(key, epoch, file, it) }
                if (member == null) refused += file.id else store.sawEpochCard(file.id, epoch.id, member)
            }
        }
        return view()
    }

    private var listed: List<AppDataFile> = emptyList()

    private fun parsed(): Map<String, Epoch> =
        store
            .epochs()
            .values
            .mapNotNull { Epoch.parse(Epoch.PREFIX + it.id, it.bytes) }
            .associateBy { it.id }

    private fun view(): View {
        val known = store.epochs()
        return View(
            epochs = parsed(),
            cards = store.epochCards().groupBy({ it.epoch }, { it.member }),
            firstSeen = known.mapValues { it.value.firstSeen },
            files = listed.filter { Epoch.isEpoch(it.name) }.groupBy({ it.name.removePrefix(Epoch.PREFIX) }, { it.id }),
            cardFiles =
                listed
                    .groupBy(
                        { EpochCard.epochOf(it.name) },
                        { it.id },
                    ).filterKeys { it != null }
                    .mapKeys { it.key!! },
        )
    }

    private fun tree(view: View, start: String): EpochTree =
        EpochTree(view.epochs, view.cards, EpochTree.rootOf(view.epochs, start))

    companion object {
        /**
         * How long a device may be away and still follow the library's epochs, and how long
         * a superseded epoch stays; a device of an older build not seen for this long no
         * longer holds back the move to epochs.
         */
        val GRACE: Duration = Duration.ofDays(30)

        /** Publishing tries per run before the rest waits for the next run (forks keep losing). */
        private const val MOST_TRIES = 3

        /** Salts a recovery key given is tried with on joining: each costs a derivation. */
        private const val MOST_DERIVED = 4
    }
}
