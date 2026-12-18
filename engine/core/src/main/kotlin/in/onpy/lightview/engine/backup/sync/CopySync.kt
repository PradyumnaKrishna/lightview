// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup.sync

import `in`.onpy.lightview.engine.backup.file.BackupLevel
import `in`.onpy.lightview.engine.backup.file.SyncItems
import `in`.onpy.lightview.engine.backup.sync.crypto.DataKey
import `in`.onpy.lightview.engine.backup.sync.crypto.DeviceKeys
import `in`.onpy.lightview.engine.backup.sync.crypto.Epoch
import `in`.onpy.lightview.engine.backup.sync.crypto.Roster
import `in`.onpy.lightview.engine.backup.sync.epochs.Keys
import `in`.onpy.lightview.engine.backup.sync.format.Condemned
import `in`.onpy.lightview.engine.backup.sync.format.CopyFile
import `in`.onpy.lightview.engine.backup.sync.format.CopySummary
import `in`.onpy.lightview.engine.backup.sync.format.DeviceEntry
import `in`.onpy.lightview.engine.backup.sync.format.DeviceInfo
import `in`.onpy.lightview.engine.backup.sync.format.FileKind
import `in`.onpy.lightview.engine.backup.sync.format.ItemKind
import `in`.onpy.lightview.engine.backup.sync.format.Logical
import `in`.onpy.lightview.engine.backup.sync.format.Read
import `in`.onpy.lightview.engine.backup.sync.format.read
import `in`.onpy.lightview.engine.backup.sync.space.AppData
import `in`.onpy.lightview.engine.backup.sync.space.AppDataFile
import `in`.onpy.lightview.engine.backup.sync.state.SyncStore
import `in`.onpy.lightview.engine.data.choices.Choices
import `in`.onpy.lightview.engine.source.budget.DownloadBudget
import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * A copy is written, read back and listed in this device's entry before anything it replaces is
 * deleted. Deletes go through a journal on the phone, so a run stopped part-way finishes them next
 * time.
 */
internal class CopySync(
    private val data: AppData,
    private val key: DataKey,
    private val choices: Choices,
    private val store: SyncStore,
    private val syncItems: SyncItems,
    private val budget: DownloadBudget,
    private val device: DeviceInfo,
    private val clock: Clock,
    private val signer: DeviceKeys? = null,
    private val roster: Roster? = null,
    private val head: String? = null,
) {
    private val entries = DeviceEntries(data, key, store, device, clock, signer, head)

    fun copies(): List<CopySummary> =
        store
            .ownEntry()
            .kept
            ?.copies
            .orEmpty()
            .sortedBy { it.seq }

    fun due(): Boolean {
        val newest = copies().lastOrNull() ?: return true
        return Duration.between(newest.at, clock.instant()) >= EVERY.minus(SLACK)
    }

    sealed interface Outcome {
        data class Committed(val copy: CopySummary) : Outcome

        data object BudgetSpent : Outcome

        data object Damaged : Outcome

        /** Writes are stopped, or the library was deleted as the copy went up: nothing of it stays. */
        data object Stopped : Outcome
    }

    /** Runs after [ChoiceSync.run]; it lists what [ContentSync.upload] sent so far, the rest the next copy. */
    fun commit(level: BackupLevel): Outcome {
        val stream = store.stream()
        check(stream.isNotEmpty()) { "Choices sync first, which starts this device's stream" }
        val now = clock.instant()
        if (store.writesStopped) return Outcome.Stopped
        // Numbered from the entry's count, taken before the upload as the entry's own seq is:
        // a newer copy never has a lower number, and no two uploads share a name, even when
        // one failed after Drive made its file (swept by [expire] as unlisted).
        val logical = Logical.copy(stream, store.nextEntrySeq())
        val opsNext = store.nextSeq
        val items = itemsAt(level)
        val copy =
            CopyFile(
                stream,
                logical.n,
                now,
                device.appVersion,
                level,
                syncItems.folders(),
                opsNext,
                choices.log.snapshotOps(),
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
        val replaced = copies()
        val entry = entries.write(force = true) { it.copy(copies = listOf(summary)) }
        // The library may have been deleted while the copy went up: neither stays.
        val written = listOfNotNull(fileId, store.ownEntry().fileId)
        if (Deletion.undoIfDeleted(data, key.libraryId, store, written)) return Outcome.Stopped
        expire(stream, entry, replaced, opsNext)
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
            data.file(fileId)?.takeIf { it.size <= FileKind.Copy.most }?.let { file ->
                budget.reserving(file.size) { reservation ->
                    data.read(fileId, FileKind.Copy.most)?.let {
                        reservation.transferred(it.size.toLong())
                        file to it
                    }
                }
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
     * Also sweeps orphans an upload cut short left. Only names this device's stream makes are
     * looked for, so another device's file is never touched.
     */
    private fun expire(stream: String, entry: DeviceEntry, expired: List<CopySummary>, opsNext: Long) {
        val listed = entry.copies.mapTo(mutableSetOf()) { it.seq }
        val packs = store.packs().mapTo(mutableSetOf()) { it.name.name }
        val listing = data.list()
        val names = listing.mapTo(mutableSetOf()) { it.name }
        val unindexed =
            (0 until store.packsNumbered)
                .map { Logical.pack(stream, it) }
                .filter { it.name !in packs && key.nameOf(Logical.index(stream, it.n).name) !in names }
        val gone =
            expired.map { key.nameOf(Logical.copy(stream, it.seq).name) }.toSet() +
                (1..entry.seq).filter { it !in listed }.map { key.nameOf(Logical.copy(stream, it).name) } +
                unindexed.map { key.nameOf(it.name) } +
                (store.batchesFrom until opsNext).map { key.nameOf(Logical.ops(stream, it).name) }
        listing.filter { it.name in gone }.forEach { store.journal(it.id, it.name) }
        expired.forEach { store.forgetCopy(Logical.copy(stream, it.seq).name) }
        store.batchesGoneBefore(opsNext)
    }

    fun finishDeletes() {
        for ((fileId, _) in store.journaled()) {
            data.delete(fileId)
            store.deleted(fileId)
        }
    }

    /** Items only in packs their writers condemned are left out (this device sends its own instead). */
    private fun itemsAt(level: BackupLevel): List<String> {
        if (level == BackupLevel.Data) return emptyList()
        val kept =
            syncItems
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
        val EVERY: Duration = Duration.ofDays(1)

        /** A copy is due this much before a day is up, so copies keep their hour. */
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
