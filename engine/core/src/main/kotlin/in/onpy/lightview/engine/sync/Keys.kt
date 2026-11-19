// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.backup.BackupKey
import `in`.onpy.lightview.engine.backup.Passphrase
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.user.ClockTime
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
 * 0. A deletion of Drive's data ([KeyIntent.DeleteAll]) marks the library deleted, then
 *    deletes the rest ([Deletion.deleteAll]); until it is done, nothing else runs, a turn-on
 *    asked meanwhile included, which then starts a new library.
 * 1. A turn-on intent joins (or starts) the library with the recovery key given or kept.
 *    Libraries marked deleted ([Deletion]) are never joined: their epochs, cards and keyrings
 *    are passed over as if gone, so a new library starts in their place.
 * 2. A library marked deleted stops this device ([SyncProblem.LibraryDeleted]): nothing is
 *    put back or written, and its choices stay.
 * 3. Before the library has epochs, the keyring is checked as builds before epochs did
 *    ([legacy]), and the library moves to epochs once every device in use reads them: the
 *    genesis, made alike by every device ([Epoch.genesis]).
 * 4. With epochs: the head is computed ([EpochTree]) and taken (its key from this device's
 *    box, or the recovery key), this device signs in (its card at the head, its earlier
 *    files signed), and each key intent not yet done in the head's chain is published as one
 *    epoch on the head; an epoch of this device's that lost a fork is published again on
 *    the winner, under the same recovery key. Nothing in Drive is ever rewritten: an intent
 *    is done when the head's chain shows it, whoever's epoch did it.
 * 5. The head's recovery key is kept as this device's, unless one the user was shown is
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
     * keeps it from syncing as it should (one that [SyncProblem.stopsWrites]: nothing may be written),
     * how turning on settled when it was asked ([turnOn]), whether the recovery key kept
     * here gave way to a newer one the user asked for on another device ([keyReplaced]): the
     * user is told once, as this device now shows that one; and the files a deletion of
     * Drive's data stopped part-way left ([deleting]), null when none is under way.
     */
    data class Report(
        val membership: Membership?,
        val problem: SyncProblem?,
        val turnOn: Unlock.State?,
        val keyReplaced: Boolean = false,
        val deleting: Int? = null,
    )

    /** Not read again in this process: not an epoch or a card, or a deleted library's. */
    private val refused = mutableSetOf<String>()

    /**
     * One run of the stage. A problem that [SyncProblem.stopsWrites] is kept as the write
     * stop ([SyncStore.stop]), and the stop is cleared once a run takes the library's keys in
     * Drive (the head, or the keyring before epochs). A change to the keys a sync of choices
     * met ([SyncStore.keysDue]) is taken by either; otherwise (a damaged keyring, the
     * passphrase changed elsewhere, a failure) it stays due, and nothing is written meanwhile.
     *
     * @param join whether a turn-on intent is tried: false while the user is still to give
     *   a recovery key the last try asked for.
     * @param keepGoing asked between deletes of Drive's data: once false, the deletion stops
     *   ([Report.deleting]) and goes on in a later run. The rest of a run is never cut.
     * @throws SourceException when Drive can't be reached for now; the change stays due.
     */
    fun run(join: Boolean = true, keepGoing: () -> Boolean = { true }): Report =
        runOnce(join, keepGoing).also {
            val stop = it.problem?.takeIf(SyncProblem::stopsWrites)
            if (stop != null || took) {
                if (store.stop != stop) store.stop = stop
                if (store.keysDue) store.keysDue = false
            }
        }

    private fun runOnce(join: Boolean, keepGoing: () -> Boolean): Report {
        before = store.epochs()
        replaced = false
        took = false
        var m = local.membership()
        val pending = intents.pending()
        pending.filterIsInstance<KeyIntent.DeleteAll>().firstOrNull()?.let { intent ->
            val left = deleteAll(intent, keepGoing)
            if (left > 0) return Report(m, null, null, deleting = left)
            intents.satisfied(intent.id)
        }
        var turnOn: Unlock.State? = null
        val turnOnIntent = pending.filterIsInstance<KeyIntent.TurnOn>().lastOrNull()?.takeIf { join }
        if (m == null && turnOnIntent == null) return Report(null, null, null)
        marks =
            data.list(Deletion.PREFIX).mapNotNull { f -> Deletion.libraryOf(f.name)?.let { it to f } }.toMap()
        turnOnIntent?.let { intent ->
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
        val wanted = pending.filterNot { it is KeyIntent.TurnOn || it is KeyIntent.DeleteAll }
        marks[joined.key.libraryId]?.let { file ->
            val mark = Deletion.read(data, file)
            return Report(joined, stopped(SyncProblem.LibraryDeleted(mark.device), wanted), turnOn)
        }
        val (after, problem) = if (joined.head == null) legacy(joined, wanted) else epochs(joined, wanted)
        return Report(after, problem, turnOn, replaced)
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
        return Roster(tree(view, membership).roster(epoch).mapValues { it.value.signKey })
    }

    /**
     * Marks every listed library first (one whose key was lost included), so no device puts any of
     * them back meanwhile.
     */
    private fun deleteAll(intent: KeyIntent.DeleteAll, keepGoing: () -> Boolean): Int {
        val marked = data.list(Deletion.PREFIX).mapNotNullTo(mutableSetOf()) { Deletion.libraryOf(it.name) }
        val listed =
            data.list(Epoch.PREFIX).filter { Epoch.isEpoch(it.name) }.mapNotNull { file ->
                data.read(file.id, Epoch.MOST)?.let { Epoch.parse(file.name, it) }?.library
            }
        (setOfNotNull(intent.libraryId) + listed - marked).forEach {
            Deletion.write(data, it, device().name, clock.instant())
        }
        return Deletion.deleteAll(data, keepGoing).also { if (it == 0) user.startSyncStream("") }
    }

    private class Joining(val membership: Membership?, val state: Unlock.State)

    /** Joins (or starts) the library with [given], or the recovery key kept here; [m] stays unless it opens. */
    private fun join(m: Membership?, given: Passphrase?): Joining {
        val kept = local.passphraseKey()
        val tried = given ?: local.passphrase()
        return try {
            val view = refresh(null)
            if (view.epochs.isNotEmpty()) {
                joinEpochs(m, view, kept, tried, typed = given != null)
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
                    deleted = marks.keys,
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
                        keyringKey = joined.passphraseKey,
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
     * Joins a library on epochs, as [view] shows them: finds an epoch [kept] or [tried] opens (the newest first,
     * deriving a key for at most [MOST_DERIVED] salts), trusts it as written by a holder of
     * the recovery key, follows the tree from the oldest of its parents to the head, and
     * takes the head's keys with the recovery key.
     */
    private fun joinEpochs(m: Membership?, view: View, kept: BackupKey?, tried: Passphrase?, typed: Boolean): Joining {
        val epochs = view.epochs.values
        // A key kept here, not typed now, takes only the epochs this device knows; and no
        // epoch without a parent is taken but the genesis this device knows, if it knows one.
        val known = listOfNotNull(m?.head, m?.genesis).takeIf { !typed && m != null }
        val candidates =
            epochs.filter { e ->
                (known == null || e.id in known) && (e.parent != null || m?.genesis == null || e.id == m.genesis)
            }
        // Epochs nothing builds on first: the head is one, and today's recovery key opens it.
        val ordered = candidates.sortedBy { e -> epochs.any { it.parent == e.id } }

        fun opened(k: BackupKey, text: Passphrase?) =
            ordered.firstOrNull { it.keys(k) != null }?.let {
                it to
                    NewPassphrase(k, text)
            }

        fun derived(text: Passphrase) =
            ordered
                .map {
                    it.salt
                }.distinctBy { b64(it) }
                .take(MOST_DERIVED)
                .firstNotNullOfOrNull { opened(derive(text, it), text) }
        // A key the user typed now comes first: where the library is contested, its branch is the one followed.
        val start =
            (if (typed) tried?.let(::derived) else null)
                ?: kept?.let { opened(it, local.passphrase()) }
                ?: tried?.takeIf { !typed }?.let(::derived)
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
                chosen = if (typed) epoch.id else m?.chosen,
            )
        val (followed, tree) =
            follow(provisional, emptyList(), tried)
                ?: return Joining(null, Unlock.State.NeedsKey(libraryExists = true, wrong = typed))
        val joined = followed.copy(genesis = m?.genesis ?: tree.root.takeIf { it.parent == null }?.id)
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
     * build added, taken; or its passphrase changed elsewhere, which the user settles. The
     * keyring is left as it is: a recovery key changed here, or a removal (which draws one),
     * waits for the first epoch, so every device makes the same genesis from the keyring in
     * Drive. Once in step and every device in use reads epochs ([mayMoveOn]), the library
     * moves to them; once another device moved it, this one follows to the genesis it makes
     * from the keyring too, and to no other epoch. A keyring gone from Drive is
     * [SyncProblem.LibraryDeleted] by no one: nothing is made again in its place.
     */
    private fun legacy(m0: Membership, wanted: List<KeyIntent>): Pair<Membership, SyncProblem?> {
        var m = m0
        val moved = refresh(null).epochs.isNotEmpty()
        val file =
            m.keyringFile?.let(data::file)
                ?: data.list(Keyring.FILE).firstOrNull { it.name == Keyring.FILE }
                ?: return m to stopped(SyncProblem.LibraryDeleted(device = null), wanted)
        var keyring = (readKeyring(data, file) as? Keyring.Decoded.Valid)?.keyring ?: return m to SyncProblem.Damaged(1)
        if (file.id != m.keyringFile) m = m.copy(keyringFile = file.id).also(local::keep)
        // Kept before builds kept the keyring's key: this device's, which it was then.
        val kept = m.keyringKey ?: local.passphraseKey() ?: return m to SyncProblem.PassphraseChanged
        val problem =
            when (standing(keyring, kept, m.salt ?: keyring.salt, m.key)) {
                KeyringStanding.InStep -> {
                    null
                }

                KeyringStanding.Newer -> {
                    m = m.copy(key = keyring.unwrap(kept)!!.plus(m.key)).also(local::keep)
                    null
                }

                // A key changed here by a build that wrapped the keyring again: done as it did,
                // once, and the library moves on in a later run, from the keyring as written.
                KeyringStanding.ChangedHere -> {
                    if (moved) return m to SyncProblem.KeyChanged
                    keyring = Keyring.wrap(m.key, kept, version = keyring.version)
                    data.update(file.id, keyring.encode().toByteArray())
                    m = m.copy(salt = kept.salt, keyringKey = kept).also(local::keep)
                    took = true
                    return m to null
                }

                KeyringStanding.ChangedElsewhere, KeyringStanding.OtherKey -> {
                    if (keyring.current.keyId == m.key.id) SyncProblem.PassphraseChanged else SyncProblem.KeyChanged
                }

                KeyringStanding.Damaged -> {
                    SyncProblem.Damaged(1)
                }
            }
        if (problem == null && m.keyringKey == null) m = m.copy(keyringKey = kept).also(local::keep)
        took = problem == null
        if (problem == null && (moved || mayMoveOn())) return genesis(m, keyring, kept, wanted, create = !moved)
        for (intent in wanted) {
            when (intent) {
                // Asked by a build before removals drew a key: it only tidies.
                is KeyIntent.Remove -> {
                    if (intent.newRecoveryKey == null) {
                        tidy(m, intent.stream)
                        intents.satisfied(intent.id)
                    }
                }

                is KeyIntent.ChangeKey -> {
                    problem?.let { intents.failed(intent.id, it) }
                }

                is KeyIntent.TurnOn, is KeyIntent.DeleteAll -> {}
            }
        }
        return m to problem
    }

    /**
     * Moves the library to epochs: the genesis made from [keyring] with [kept], its key, the
     * same file on every device ([Epoch.genesis]); uploaded when [create] and it isn't there
     * already. Another device having moved first ([create] false), only that file is taken;
     * any other is the user's to settle with the recovery key. The keyring is never written
     * again, and recovery keys asked here since are published on the genesis.
     */
    private fun genesis(
        m: Membership,
        keyring: Keyring,
        kept: BackupKey,
        wanted: List<KeyIntent>,
        create: Boolean,
    ): Pair<Membership, SyncProblem?> {
        val keys = keyring.unwrap(kept)!!
        val genesis = Epoch.genesis(keys, kept)
        if (data.list(Epoch.PREFIX).none { it.name == genesis.name }) {
            if (!create) return m to SyncProblem.KeyChanged
            data.create(genesis.name, genesis.bytes)
        }
        val text = local.passphrase()?.takeIf { local.passphraseKey()?.sameAs(kept) == true }
        val moved =
            m
                .copy(
                    key = keys.plus(m.key).current(genesis.keyId),
                    keyringFile = null,
                    salt = null,
                    keyringKey = null,
                    genesis = genesis.id,
                    head = genesis.id,
                    headAt = clock.instant(),
                    recovery = NewPassphrase(kept, text),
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

    private class Plan(val removed: Set<String>, val recovery: NewPassphrase, val at: ClockTime?)

    private fun epochs(m0: Membership, wanted: List<KeyIntent>): Pair<Membership, SyncProblem?> {
        var view = refresh(m0.key, m0.head)
        if (vanished) return m0 to stopped(SyncProblem.LibraryDeleted(device = null), wanted)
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
        // Gone though put back when deleted while the head: superseded and collected while
        // this device was away. Nothing in Drive can be checked against what it took, and a
        // removed device may know the recovery key kept here: the user gives it.
        if (m0.head !in view.epochs) return m0 to keyChanged(keyed)
        val rollback = rollback(view, m0.head!!)
        var (m, tree) = follow(m0, keyed, null) ?: return m0 to keyChanged(keyed)
        m = finishPending(m, tree)
        m = signIn(m, tree, stream)
        tree = tree(view(), m)
        var tries = 0
        while (tries++ < MOST_TRIES) {
            val plan = plan(m, tree, keyed, stream) ?: break
            m = publish(m, tree, plan, stream)
            val followed = follow(m, keyed, null) ?: return m to keyChanged(keyed)
            m = signIn(followed.first, followed.second, stream)
            tree = tree(view(), m)
        }
        val waiting = settle(m, tree, keyed)
        adopt(m, keyed, waiting)
        view = view()
        collect(view, tree)
        m = prune(m, tree, view)
        took = true
        return m to rollback
    }

    /**
     * Epochs deleted that nothing collects yet: this device's
     * head, put back by [refresh] from what it read ([putBack]), or the head a device seen in
     * the last [GRACE] says it took, gone from Drive with nothing built on it.
     */
    private fun rollback(view: View, head: String): SyncProblem? {
        if (putBack) {
            return SyncProblem.Rollback(
                view.epochs[head]
                    ?.by
                    ?.let(::nameOf)
                    .orEmpty(),
            )
        }
        val now = clock.instant()
        val gone =
            store.peers().firstOrNull { peer ->
                val said = peer.entry?.head ?: return@firstOrNull false
                Duration.between(peer.lastSeen, now) < GRACE && said !in view.epochs &&
                    view.epochs.values.none { it.parent == said }
            }
        return gone?.let { SyncProblem.Rollback(it.name) }
    }

    private fun nameOf(stream: String): String? = store.peers().firstOrNull { it.stream == stream }?.name

    private fun keyChanged(wanted: List<KeyIntent>): SyncProblem = stopped(SyncProblem.KeyChanged, wanted)

    private fun stopped(problem: SyncProblem, wanted: List<KeyIntent>): SyncProblem =
        problem.also { wanted.forEach { intents.failed(it.id, problem) } }

    /**
     * Null when this device can't take the head (it was removed, or the recovery key changed while
     * it was away), or the library is contested.
     */
    private fun follow(m: Membership, wanted: List<KeyIntent>, passphrase: Passphrase?): Pair<Membership, EpochTree>? {
        var at = m
        repeat(MOST_TRIES) {
            val tree = tree(refresh(at.key, at.head), at)
            if (tree.contested) return null
            val taken = (take(at, tree, wanted, passphrase) ?: return null).copy(root = tree.root.id)
            if (taken.head == at.head && taken.key.id == at.key.id && taken.root == at.root) {
                if (at !== m) local.keep(at)
                return at to tree
            }
            at = taken
        }
        if (at !== m) local.keep(at)
        return at to tree(view(), at)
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
     * Every stream a pending removal names is left out, so no device being removed is given a new
     * key. The recovery key is the one asked for last, by the tap's clock on any device.
     */
    private fun plan(m: Membership, tree: EpochTree, wanted: List<KeyIntent>, stream: String): Plan? {
        val head = tree.head
        val authors = tree.authors(head).keys
        if (stream !in authors) return null
        val roster = tree.roster(head).keys
        val open = wanted.filterNot { done(it, tree) }
        val lost =
            m.authored.filter { a -> tree.chain.none { it.id == a.epoch } && (a.removed intersect roster).isNotEmpty() }
        val missing = m.key.generations.any { it.id !in head.keyIds }
        val unnamed = (roster - authors).isNotEmpty()
        if (open.isEmpty() && lost.isEmpty() && !missing && !unnamed) return null
        val removed =
            (wanted.filterIsInstance<KeyIntent.Remove>().map { it.stream } + lost.flatMap { it.removed })
                .filter { it in roster && it != stream }
                .toSet()
        // A removal needs a key no member being removed holds: one asked here that no epoch in
        // Drive is wrapped with yet (a later one done since included), or a lost removal's of them.
        val asked =
            if (removed.isEmpty()) {
                listOfNotNull(m.recovery?.let { it to head.at }) +
                    lost.map { it.recovery to it.at } +
                    open.mapNotNull { intent -> keyOf(intent)?.let { it to atOf(intent) } }
            } else {
                val epochs = parsed().values
                lost.filter { it.removed.containsAll(removed) }.map { it.recovery to it.at } +
                    wanted.mapNotNull { intent ->
                        keyOf(intent)
                            ?.takeIf { k ->
                                epochs.none { it.keys(k.key) != null }
                            }?.let { it to atOf(intent) }
                    }
            }
        // The last asked wins; of two asked at once, the later here.
        val (recovery, at) = asked.reduceOrNull { a, b -> if (newer(a.second, b.second)) a else b } ?: return null
        return Plan(removed, recovery, at)
    }

    /** Kept first, with its key and as pending, so a crash after the upload loses neither. */
    private fun publish(m: Membership, tree: EpochTree, plan: Plan, stream: String): Membership {
        val head = tree.head
        val next = m.key.rotated()
        val members = tree.roster(head).values.filter { it.stream !in plan.removed }
        val epoch = Epoch.make(head, stream, m.device!!, next, plan.recovery, plan.at, plan.removed, members)
        val kept =
            m
                .copy(
                    key = next.current(m.key.id),
                    pending = epoch.bytes,
                    authored = m.authored + Authored(epoch.id, next.id, plan.removed, plan.recovery, plan.at),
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
            is KeyIntent.TurnOn, is KeyIntent.DeleteAll -> null
        }

    private fun atOf(intent: KeyIntent): ClockTime? =
        when (intent) {
            is KeyIntent.Remove -> intent.at
            is KeyIntent.ChangeKey -> intent.at
            is KeyIntent.TurnOn, is KeyIntent.DeleteAll -> null
        }

    /** The genesis's (null) is the oldest. */
    private fun newer(a: ClockTime?, b: ClockTime?): Boolean =
        a != null && (b == null || a.at > b.at || (a.at == b.at && a.n > b.n))

    /**
     * Done when its key opens an epoch in the chain or a later ask is there (the user's last ask
     * wins); a removal also once the device is gone from the head.
     */
    private fun done(intent: KeyIntent, tree: EpochTree): Boolean {
        val key = keyOf(intent) ?: return false
        val at = atOf(intent)
        val keyed = tree.chain.any { newer(it.at, at) || it.keys(key.key) != null }
        return keyed &&
            (
                intent !is KeyIntent.Remove ||
                    intent.stream !in tree.roster(tree.head) ||
                    tree.chain.any { intent.stream in it.removed }
            )
    }

    /** While a removal waits, so do keys asked here that no epoch is wrapped with yet: the removal may need one. */
    private fun settle(m: Membership, tree: EpochTree, wanted: List<KeyIntent>): List<KeyIntent> {
        val removing = wanted.any { it is KeyIntent.Remove && !done(it, tree) }
        val epochs = parsed().values
        return wanted.filter { intent ->
            if (!done(intent, tree)) return@filter true
            val key = keyOf(intent)
            if (removing && key != null && epochs.none { it.keys(key.key) != null }) return@filter true
            if (intent is KeyIntent.Remove) tidy(m, intent.stream)
            intents.satisfied(intent.id)
            false
        }
    }

    private fun tidy(m: Membership, stream: String) {
        if (stream == user.syncState().stream) return
        DeviceEntries(data, m.key, user, store, device(), clock, m.signer, m.head).remove(stream)
    }

    /**
     * Never while a key the user was shown here waits to be published; again while the passphrase
     * couldn't be kept (the phone was locked).
     */
    private fun adopt(m: Membership, wanted: List<KeyIntent>, waiting: List<KeyIntent>) {
        val recovery = m.recovery ?: return
        if (waiting.any { keyOf(it) != null }) return
        val kept = local.passphraseKey()
        if (kept == null || !kept.sameAs(recovery.key) || (recovery.passphrase != null && !local.passphraseKnown())) {
            local.adopt(recovery)
            val askedHere = wanted.mapNotNull(::keyOf) + m.authored.map { it.recovery }
            if (kept != null && !kept.sameAs(recovery.key) && askedHere.none { it.key.sameAs(recovery.key) }) {
                replaced = true
            }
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
     * forgotten, but what nothing may collect yet ([kept]), which goes back up: an epoch's
     * file is its bytes, so the same file. Whether [head] went back up is [putBack].
     *
     * Epochs of libraries marked deleted ([marks]) are passed over, and their cards with
     * them. When none of [key]'s library's epochs is listed and no keyring of it either
     * (another library's counts for nothing), the library is gone from Drive ([vanished]):
     * nothing goes back up, and nothing is forgotten.
     */
    private fun refresh(key: DataKey?, head: String? = null): View {
        listed = data.list(Epoch.PREFIX)
        vanished = false
        val now = clock.instant()
        parsed().values.filter { it.library in marks }.forEach { store.forgetEpoch(it.id) }
        val known = store.epochs()
        val epochFiles = listed.filter { Epoch.isEpoch(it.name) }
        val present = epochFiles.mapTo(mutableSetOf()) { it.name.removePrefix(Epoch.PREFIX) }
        for (file in epochFiles) {
            if (file.name.removePrefix(Epoch.PREFIX) in known || file.id in refused) continue
            val epoch =
                data.read(file.id, Epoch.MOST)?.let { Epoch.parse(file.name, it) }?.takeIf { it.library !in marks }
            if (epoch == null) refused += file.id else store.sawEpoch(epoch, file.id, now)
        }
        val gone = known.keys.filterNot { it in present }
        if (head != null && gone.isNotEmpty() &&
            parsed().values.none { it.id in present && it.library == key?.libraryId } &&
            data.list(Keyring.FILE).none {
                it.name == Keyring.FILE &&
                    (readKeyring(data, it) as? Keyring.Decoded.Valid)?.keyring?.libraryId == key?.libraryId
            }
        ) {
            vanished = true
            return view()
        }
        val kept = head?.takeIf { gone.isNotEmpty() }?.let { kept(it, before, now) }.orEmpty()
        putBack = head in gone && head in kept
        for (id in gone) {
            if (id in kept) data.create(Epoch.PREFIX + id, known.getValue(id).bytes) else store.forgetEpoch(id)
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

    private var before: Map<String, SyncStore.EpochFile> = emptyMap()

    private var putBack = false

    private var vanished = false

    private var marks: Map<String, AppDataFile> = emptyMap()

    /** Whether this run took the library's keys in Drive: the keyring before epochs, or the head. */
    private var took = false

    private var replaced = false

    /**
     * From the head up, each epoch with nothing built on it first seen less than [GRACE] ago, as a
     * device may still be at it.
     */
    private fun kept(head: String, known: Map<String, SyncStore.EpochFile>, now: Instant): Set<String> {
        val epochs = parsed()

        fun recent(id: String) = known[id]?.let { Duration.between(it.firstSeen, now) < GRACE } == true
        return buildSet {
            var at: String? = head
            while (at != null && at in epochs) {
                val built = epochs.values.filter { it.parent == at }
                if (built.isNotEmpty() && built.none { recent(it.id) }) break
                add(at)
                at = epochs.getValue(at).parent
            }
        }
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

    /** Rooted no higher than before: an epoch put back above that changes nothing. */
    private fun tree(view: View, m: Membership): EpochTree =
        EpochTree(view.epochs, view.cards, EpochTree.rootOf(view.epochs, m.head!!, m.root), m.chosen)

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
