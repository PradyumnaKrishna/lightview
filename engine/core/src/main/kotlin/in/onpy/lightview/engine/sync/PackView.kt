// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.backup.BackupLevel
import `in`.onpy.lightview.engine.backup.LibraryBackup
import `in`.onpy.lightview.engine.store.Memo
import java.time.Duration
import java.time.Instant

/**
 * What Drive's packs mean to this device now, worked out once and shared by every stage
 * that asks: Fetch (what it lacks), Details (what it leaves to Fetch) and Upload (what no
 * live pack carries). The pipeline asks at every step, so [now] keeps its answer until
 * what it reads changes: the items, files and devices [store] knows, or what this device
 * keeps and lists ([LibraryBackup.changes]).
 */
class PackView(private val store: SyncStore, private val backup: LibraryBackup) {
    private val memo =
        Memo<Triple<Long, Long, DataKey>, Snapshot> { (_, _, key) -> Snapshot(key) }

    /** When [stale] last answered true. */
    @Volatile private var askedAt: Instant? = null

    /**
     * Whether a stage should have Choices bring this view up to date first: before Upload
     * packs, or Details reads originals, what another device packed since would otherwise
     * be sent or downloaded again. True when other devices' indexes were last read ([read]:
     * when a Choices run last finished; null for never) [FRESH] or more before [now], and no
     * answer within [FRESH] was true; the caller then asks for Choices. So a Choices run that
     * can't happen (offline, a problem) holds a stage back at most once per [FRESH], and the
     * stage goes on with the view it has.
     */
    fun stale(read: Instant?, now: Instant): Boolean {
        val since = listOfNotNull(read, askedAt).maxOrNull()
        if (since != null && Duration.between(since, now) < FRESH) return false
        askedAt = now
        return true
    }

    fun now(key: DataKey): Snapshot = memo[Triple(store.changes.count, backup.changes(), key)]

    inner class Snapshot internal constructor(private val key: DataKey) {
        private val items = store.items()
        private val listed by lazy { backup.listedContents() }
        private val holdings = backup.holdings()

        /** Packs their writers mean to delete: nothing new is taken from them, nor counted on. */
        private val condemned =
            store.peers().flatMapTo(mutableSetOf()) { peer ->
                peer.entry
                    ?.condemned
                    .orEmpty()
                    .map { it.pack }
            }

        val packFiles: Map<String, String> by lazy {
            store
                .packs()
                .mapNotNull { p -> store.fileNamed(key.nameOf(p.name.name))?.let { p.name.name to it } }
                .toMap()
        }

        private val available: List<SyncStore.Item> by lazy {
            items.filter { !it.here && !it.unreadable && it.pack !in condemned && it.pack in packFiles }
        }

        private val carried: Set<Triple<String, ItemKind, Long>> by lazy {
            items
                .filter { !it.unreadable && it.pack !in condemned }
                .mapTo(mutableSetOf()) { Triple(it.fingerprint, it.kind, it.version) }
        }

        val covered: Set<String> by lazy {
            available
                .filter { it.kind == ItemKind.Details }
                .mapNotNullTo(mutableSetOf()) { it.hint?.takeIf { hint -> hint !in holdings.kept } }
        }

        private val wanted =
            Memo<Pair<Long, Set<String>>, List<SyncStore.Item>> { (previewsSince, also) ->
                val details =
                    available
                        .filter { it.kind == ItemKind.Details && it.hint in listed && it.hint !in holdings.kept }
                        .distinctBy { it.id }
                val coming = details.mapTo(mutableSetOf()) { it.hint }
                val previews =
                    available
                        .filter { item ->
                            val hint = item.hint
                            item.kind == ItemKind.Preview && hint in listed && hint !in holdings.previews &&
                                (hint in holdings.kept || hint in coming) &&
                                ((listed[hint] ?: Long.MIN_VALUE) >= previewsSince || item.id in also)
                        }.distinctBy { it.id }
                details + previews
            }

        /** See [ContentSync.wanted]. */
        fun wanted(previewsSince: Long, also: Set<String>): List<SyncStore.Item> = wanted[previewsSince to also]

        fun carries(fingerprint: String, kind: ItemKind): Boolean = Triple(fingerprint, kind, kind.version) in carried

        fun toUpload(level: BackupLevel): Int {
            if (level == BackupLevel.Data) return 0
            return holdings.kept.entries.sumOf { (content, fingerprint) ->
                val details = if (carries(fingerprint.hex, ItemKind.Details)) 0 else 1
                val preview =
                    level == BackupLevel.Complete && content in holdings.previews &&
                        !carries(fingerprint.hex, ItemKind.Preview)
                details + if (preview) 1 else 0
            }
        }
    }

    companion object {
        /** How old a view may be when Upload packs or Details reads originals; see [stale]. */
        val FRESH: Duration = Duration.ofMinutes(15)
    }
}
