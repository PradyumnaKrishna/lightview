// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.backup.BackupLevel
import `in`.onpy.lightview.engine.backup.LibraryBackup
import `in`.onpy.lightview.engine.budget.DownloadBudget
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.user.UserData
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

enum class BackupEvery(val period: Duration) {
    Daily(Duration.ofDays(1)),
    Weekly(Duration.ofDays(7)),
}

/**
 * A copy is written, read back and listed in this device's entry before anything it replaces is
 * deleted. Deletes go through a journal on the phone, so a run stopped part-way finishes them next
 * time.
 */
class CopySync(
    private val data: AppData,
    private val key: DataKey,
    private val user: UserData,
    private val store: SyncStore,
    private val backup: LibraryBackup,
    private val budget: DownloadBudget,
    private val device: DeviceInfo,
    private val clock: Clock,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val signer: DeviceKeys? = null,
    private val roster: Roster? = null,
    private val head: String? = null,
) {
    private val entries = DeviceEntries(data, key, user, store, device, clock, signer, head)

    fun copies(): List<CopySummary> =
        store
            .ownEntry()
            .kept
            ?.copies
            .orEmpty()
            .sortedBy { it.seq }

    fun due(every: BackupEvery, asked: Boolean): Boolean {
        if (asked) return true
        val newest = copies().lastOrNull() ?: return true
        return Duration.between(newest.at, clock.instant()) >= every.period.minus(SLACK)
    }

    sealed interface Outcome {
        data class Committed(val copy: CopySummary) : Outcome

        data object BudgetSpent : Outcome

        data object Damaged : Outcome

        /** [device], of an older build, is in use: no copy is written until it is updated ([SyncStore.holdingBack]). */
        data class HeldBack(val device: String) : Outcome

        /** Writes are stopped, or the library was deleted as the copy went up: nothing of it stays. */
        data object Stopped : Outcome
    }

    /** Runs after [ChoiceSync.run] and [ContentSync.upload], so the copy lists what this device just sent. */
    fun commit(level: BackupLevel): Outcome {
        val stream = user.syncState().stream
        check(stream.isNotEmpty()) { "Choices sync first, which starts this device's stream" }
        val now = clock.instant()
        if (store.writesStopped) return Outcome.Stopped
        store.holdingBack(now)?.let { return Outcome.HeldBack(it.name) }
        // Numbered from the entry's count, taken before the upload as the entry's own seq is:
        // a newer copy never has a lower number, and no two uploads share a name, even when
        // one failed after Drive made its file (swept by [expire] as unlisted).
        val logical = Logical.copy(stream, store.nextEntrySeq())
        val opsNext = user.syncState().next_seq
        val items = itemsAt(level)
        val copy =
            CopyFile(
                stream,
                logical.n,
                now,
                device.appVersion,
                level,
                backup.folders(),
                opsNext,
                user.snapshotOps(),
                items,
            )
        val name = key.nameOf(logical.name)
        val sealed = key.seal(logical.name, copy.encode())
        // Counts what Drive accepted of it, even when the upload fails part-way.
        val fileId =
            budget.reserving(sealed.size.toLong()) { reservation ->
                data.create(
                    name,
                    sealed,
                    key.propertiesOf(FileKind.Copy, name) + signer?.signFile(name, sealed).orEmpty(),
                    reservation::transferred,
                )
            } ?: return Outcome.BudgetSpent
        val file = AppDataFile(fileId, name, sealed.size.toLong())
        // This device's own copy, just written: what it holds is checked, not who signed it.
        val back =
            data
                .read(fileId, FileKind.Copy.most)
                ?.also { budget.record(it.size.toLong()) }
                ?.let { key.read(FileKind.Copy, file, it, roster = null) as? Read.Open }
                ?.let { CopyFile.decode(it.logical, it.plain) }
        if (back?.items != items || back.choices.size != copy.choices.size) {
            data.delete(fileId)
            return Outcome.Damaged
        }
        store.sawFile(file, FileKind.Copy)
        store.sawCopy(logical.name, items)
        val summary = CopySummary(logical.n, now, level, sealed.size.toLong(), opsNext)
        val all = copies() + summary
        val kept = Retention.keep(all, now, zone)
        val entry = entries.write(force = true) { it.copy(copies = all.filter { c -> c.seq in kept }) }
        // The library may have been deleted while the copy went up: neither stays.
        val written = listOfNotNull(fileId, store.ownEntry().fileId)
        if (Deletion.undoIfDeleted(data, key.libraryId, store, written)) return Outcome.Stopped
        expire(stream, entry, all.filter { it.seq !in kept }, opsNext)
        collect(stream, now)
        finishDeletes()
        return Outcome.Committed(summary)
    }

    /**
     * Nothing is decided when what some device keeps can't be known: absence is never evidence. A
     * removed device's packs would stay forever, so one member collects them as its own
     * ([orphaned]).
     */
    private fun collect(stream: String, now: Instant) {
        val live = liveSet() ?: return
        val orphaned = orphaned(stream, now)
        val own = store.packs().filter { it.name.stream == stream || it.name.stream in orphaned }
        val condemned =
            store
                .ownEntry()
                .kept
                ?.condemned
                .orEmpty()
        val plan =
            PackGc.plan(
                own.map { pack ->
                    PackGc.OwnPack(
                        pack.name.name,
                        store.itemsOf(pack.name.name).mapTo(mutableSetOf()) { it.id },
                        pack.at,
                    )
                },
                condemned,
                live,
                now,
            )
        for (name in plan.delete) {
            val pack = own.first { it.name.name == name }
            store.journal(pack.indexFile, key.nameOf(Logical.index(pack.name.stream, pack.name.n).name))
            store.fileNamed(key.nameOf(name))?.let { store.journal(it, key.nameOf(name)) }
        }
        if (plan.condemned != condemned) entries.write(force = true) { it.copy(condemned = plan.condemned) }
    }

    /**
     * One member collects at a time: the lowest stream among the head's members seen within
     * [Keys.GRACE]. Two that briefly both collect delete only what no kept copy lists, as each
     * would alone.
     */
    private fun orphaned(stream: String, now: Instant): Set<String> {
        val head = head ?: return emptySet()
        val epoch = store.epochs()[head]?.let { Epoch.parse(Epoch.PREFIX + head, it.bytes) } ?: return emptySet()
        val seen =
            store
                .peers()
                .filter { Duration.between(it.lastSeen, now) < Keys.GRACE }
                .mapTo(mutableSetOf(stream)) { it.stream }
        if (epoch.members.filter { it.stream in seen }.minOfOrNull { it.stream } != stream) return emptySet()
        return store
            .removedBy(head)
            .filterValues { Duration.between(it, now) >= Keys.GRACE }
            .keys - stream
    }

    private fun liveSet(): Set<String>? {
        if (store.anyUnreadable()) return null
        val live = mutableSetOf<String>()
        for (peer in store.peers()) {
            // A plain entry of a build before this layout names no copies, nor items.
            if (!peer.sealed) continue
            val entry = peer.entry ?: return null
            for (copy in entry.copies) {
                val logical = Logical.copy(peer.stream, copy.seq)
                live += store.copyItems(logical.name) ?: readItems(logical) ?: return null
            }
        }
        return live
    }

    /** A read that fails counts nothing, as [AppData.read] says nothing of what it received. */
    private fun readItems(logical: Logical): List<String>? {
        val fileId = store.fileNamed(key.nameOf(logical.name)) ?: return null
        val (file, bytes) =
            try {
                data.file(fileId)?.takeIf { it.size <= FileKind.Copy.most }?.let { file ->
                    budget.reserving(file.size) { reservation ->
                        data.read(fileId, FileKind.Copy.most)?.let {
                            reservation.transferred(it.size.toLong())
                            file to it
                        }
                    }
                }
            } catch (e: SourceException) {
                if (e.error != SourceError.NotFound) throw e
                null
            } ?: return null
        // One that waits for its writer's card is unreadable for now, as a damaged one is: nothing expires.
        val copy =
            (
                key.read(
                    FileKind.Copy,
                    file,
                    bytes,
                    roster,
                ) as? Read.Open
            )?.let { CopyFile.decode(it.logical, it.plain) }
        if (copy == null) {
            store.unreadable(fileId, FileKind.Copy)
            return null
        }
        store.sawCopy(logical.name, copy.items)
        return copy.items
    }

    /**
     * Journals the deletes a committed copy allows: this device's [expired] copies, and its
     * batches (and snapshots of builds before copies) the copy covers, below [opsNext]. With
     * its first copy in this layout, its own files of the layout before go too: its 8 MiB
     * packs (never read by this layout; its own kept data is the source) and its plain entry.
     *
     * It also sweeps this device's own orphans, files an upload cut short left that nothing
     * lists: copies numbered up to [entry]'s seq that it doesn't list, and packs whose index
     * never went up. Only names this device's stream makes are looked for, so another
     * device's file is never touched.
     */
    private fun expire(stream: String, entry: DeviceEntry, expired: List<CopySummary>, opsNext: Long) {
        val state = user.syncState()
        val listed = entry.copies.mapTo(mutableSetOf()) { it.seq }
        val packs = store.packs().mapTo(mutableSetOf()) { it.name.name }
        val listing = data.list()
        val names = listing.mapTo(mutableSetOf()) { it.name }
        val unindexed =
            (0 until state.pack_next)
                .map { Logical.pack(stream, it) }
                .filter { it.name !in packs && key.nameOf(Logical.index(stream, it.n).name) !in names }
        val gone =
            expired.map { key.nameOf(Logical.copy(stream, it.seq).name) }.toSet() +
                (1..entry.seq).filter { it !in listed }.map { key.nameOf(Logical.copy(stream, it).name) } +
                unindexed.map { key.nameOf(it.name) } +
                (state.snapshot_seq until opsNext).map { key.nameOf(Logical.ops(stream, it).name) } +
                (1..state.snapshot_gen).map { key.nameOf("snap/$stream/$it") } +
                (0 until state.next_pack).map { ChoiceSync.LEGACY_PACK_PREFIX + key.nameOf("packs/$stream/$it") } +
                "${DeviceEntries.PLAIN_PREFIX}$stream.json"
        listing.filter { it.name in gone }.forEach { store.journal(it.id, it.name) }
        user.legacyGone()
        expired.forEach { store.forgetCopy(Logical.copy(stream, it.seq).name) }
        // Gone once deleted: snapshots, old packs and the plain entry aren't looked for again.
        user.snapshotted(0, opsNext)
    }

    fun read(logical: Logical): CopyFile? {
        val name = key.nameOf(logical.name)
        val fileId = store.fileNamed(name) ?: data.list().firstOrNull { it.name == name }?.id ?: return null
        val (file, bytes) =
            try {
                val file = data.file(fileId) ?: return null
                file to (data.read(fileId, FileKind.Copy.most)?.also { budget.record(it.size.toLong()) } ?: return null)
            } catch (e: SourceException) {
                if (e.error != SourceError.NotFound) throw e
                return null
            }
        return (
            key.read(
                FileKind.Copy,
                file,
                bytes,
                roster,
            ) as? Read.Open
        )?.let { CopyFile.decode(it.logical, it.plain) }
    }

    fun finishDeletes() {
        for ((fileId, _) in store.journaled()) {
            try {
                data.delete(fileId)
            } catch (e: SourceException) {
                if (e.error != SourceError.NotFound) throw e
            }
            store.deleted(fileId)
        }
    }

    /** Items only in packs their writers condemned are left out (this device sends its own instead). */
    private fun itemsAt(level: BackupLevel): List<String> {
        if (level == BackupLevel.Data) return emptyList()
        val kept =
            backup
                .holdings()
                .kept.values
                .mapTo(mutableSetOf()) { it.hex }
        val condemned =
            store.peers().flatMapTo(mutableSetOf()) { peer ->
                peer.entry
                    ?.condemned
                    .orEmpty()
                    .map { it.pack }
            }
        return store
            .items()
            .filter {
                it.fingerprint in kept && !it.unreadable && it.pack !in condemned &&
                    (it.kind == ItemKind.Details || level == BackupLevel.Complete)
            }.map { it.id }
            .distinct()
            .sorted()
    }

    private companion object {
        /** A copy is due this much before its period is up, so daily copies keep their hour. */
        val SLACK: Duration = Duration.ofHours(2)
    }
}

/** Pure, so the rule is tested alone. A pack with any live item is never condemned. */
object PackGc {
    data class OwnPack(val name: String, val items: Set<String>, val at: Instant)

    data class Plan(val condemned: List<Condemned>, val delete: List<String>)

    /** A dead pack is condemned once this old: a new one isn't yet in any copy. */
    val CONDEMN_AFTER: Duration = Duration.ofDays(14)

    /** A condemned pack is deleted this long after, if still dead: time for any device to stop counting on it. */
    val WAIT: Duration = Duration.ofDays(7)

    fun plan(packs: List<OwnPack>, condemned: List<Condemned>, live: Set<String>, now: Instant): Plan {
        val since = condemned.associate { it.pack to it.since }
        val still = mutableListOf<Condemned>()
        val delete = mutableListOf<String>()
        for (pack in packs) {
            if (pack.items.any { it in live }) continue
            val from = since[pack.name]
            when {
                from == null -> if (Duration.between(pack.at, now) >= CONDEMN_AFTER) still += Condemned(pack.name, now)
                Duration.between(from, now) >= WAIT -> delete += pack.name
                else -> still += Condemned(pack.name, from)
            }
        }
        return Plan(still, delete)
    }
}
