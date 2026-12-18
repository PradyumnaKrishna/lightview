// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup.sync

import `in`.onpy.lightview.engine.backup.keys.BackupKeys
import `in`.onpy.lightview.engine.backup.keys.NewPassphrase
import `in`.onpy.lightview.engine.backup.keys.PassphraseRead
import `in`.onpy.lightview.engine.backup.sync.epochs.LocalKeys
import `in`.onpy.lightview.engine.backup.sync.state.Membership
import `in`.onpy.lightview.engine.backup.sync.state.Milestone
import `in`.onpy.lightview.engine.backup.sync.state.SyncStore
import `in`.onpy.lightview.engine.common.SecretStore
import `in`.onpy.lightview.engine.work.Wait
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** The membership, kept in [store]; decrypted once: read on every change of choices and every sync. */
internal class JoinedLibrary(private val store: SecretStore, private val backupKeys: BackupKeys) : LocalKeys {
    @Volatile private var joined: Membership? = null

    override fun membership(): Membership? = joined ?: store.load()?.let(Membership::decode)?.also { joined = it }

    override fun keep(membership: Membership) {
        store.save(membership.encode())
        joined = membership
    }

    override fun passphraseKey() = backupKeys.kept()

    // Read after the app's credential prompt; locked or unknown, the user is asked instead.
    override fun passphrase() = (backupKeys.passphrase() as? PassphraseRead.Known)?.passphrase

    override fun passphraseKnown() = backupKeys.passphraseKnown()

    override fun adopt(recovery: NewPassphrase) {
        recovery.passphrase?.let { backupKeys.adopt(it, recovery.key) } ?: backupKeys.adoptKey(recovery.key)
    }

    /** Not decoded, so a membership that can't be decoded fails sync's stages, not the status loaded at start. */
    fun saved(): Boolean = store.load() != null

    fun forget() {
        store.delete()
        joined = null
    }
}

/** One sync slice, turn-on or delete at a time. */
internal class SyncLock {
    private val running = Mutex()

    /** Keys, Choices and Copy waiting for [running]: a transfer holding it stops within one file. */
    private val lockWanted = AtomicInteger()

    private val runs = AtomicLong()

    /** Slices numbered up to this were cancelled ([cancel]): they stop before their next file; later ones run. */
    @Volatile private var cancelledUpTo = 0L

    /** [running] for the few-KB stages, ahead of any transfer of another lane holding it. */
    suspend fun <T> soon(block: suspend () -> T): T {
        lockWanted.incrementAndGet()
        try {
            running.lock()
        } finally {
            lockWanted.decrementAndGet()
        }
        try {
            return block()
        } finally {
            running.unlock()
        }
    }

    suspend fun <T> holding(block: suspend () -> T): T = running.withLock { block() }

    fun begin(): Long = runs.incrementAndGet()

    fun goesOn(run: Long): Boolean = cancelledUpTo < run

    fun yields(): Boolean = lockWanted.get() != 0

    fun cancelled(run: Long): Boolean = cancelledUpTo >= run

    fun cancel() {
        cancelledUpTo = runs.get()
    }
}

/** What the user is shown of sync: its status, turning on, and the problem notified. */
internal class SyncState(
    private val store: SyncStore,
    private val joined: JoinedLibrary,
    private val backupKeys: BackupKeys,
    val notices: SyncNotices,
    private val walkedInFull: () -> Boolean,
    private val previewsSince: () -> Long,
) {
    /** Off until [SyncControl.start] loads what this phone keeps: building it does no I/O. */
    val status = MutableStateFlow(SyncStatus(on = false, lastSynced = null, problem = null))

    /** For the status only: what stops writes is core's ([SyncStore.stop]). */
    @Volatile var keysProblem: SyncProblem? = null

    val turnOnWait = MutableStateFlow<Wait?>(null)

    val turningOn = Unlock()

    @Volatile var deleteLeft: Int? = null

    fun load() =
        SyncStatus(
            on = joined.saved(),
            lastSynced = store.lastSynced,
            problem = store.stop,
            keyReplaced = backupKeys.replaced(),
        )

    fun save() {
        store.lastSynced = status.value.lastSynced
    }

    fun show() = notices.problem(status.value.problem)

    fun showTurningOn() = status.update { it.copy(turningOn = turningOn.state.value) }

    fun reached(library: String, milestone: Milestone): Boolean =
        store.reached(library, milestone).also { if (it) notices.reached(milestone) }

    fun restored(library: String, contents: ContentSync, fetched: Boolean) {
        val restored =
            store.fetchedContents(library, fetched) {
                walkedInFull() && contents.wanted(previewsSince()).isEmpty()
            }
        if (restored) notices.reached(Milestone.ContentsRestored)
    }
}
