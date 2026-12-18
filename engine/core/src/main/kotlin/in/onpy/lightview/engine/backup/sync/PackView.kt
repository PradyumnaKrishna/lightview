// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup.sync

import `in`.onpy.lightview.engine.backup.file.BackupLevel
import `in`.onpy.lightview.engine.backup.file.SyncItems
import `in`.onpy.lightview.engine.backup.sync.crypto.DataKey
import `in`.onpy.lightview.engine.backup.sync.format.ItemKind
import `in`.onpy.lightview.engine.backup.sync.format.read
import `in`.onpy.lightview.engine.backup.sync.state.SyncStore
import `in`.onpy.lightview.engine.data.db.Memo
import java.time.Duration
import java.time.Instant

/**
 * Memoised because the pipeline asks at every step: worked out again only when the stores or what
 * this device keeps change.
 */
internal class PackView(private val store: SyncStore, private val syncItems: SyncItems) {
    private val memo =
        Memo<Triple<Long, Long, DataKey>, Snapshot> { (_, _, key) -> Snapshot(key) }

    fun now(key: DataKey): Snapshot = memo[Triple(store.changes.count, syncItems.changes(), key)]

    inner class Snapshot internal constructor(private val key: DataKey) {
        private val items = store.items()
        private val listed by lazy { syncItems.listedContents() }
        private val holdings = syncItems.holdings()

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
            Memo<Pair<Long, Set<ItemKind>>, List<SyncStore.Item>> { (previewsSince, kinds) ->
                val details =
                    available
                        .filter { it.kind == ItemKind.Details && it.hint in listed && it.hint !in holdings.kept }
                        .distinctBy { it.id }
                // A preview merges only into kept content: fetched alone, only those of content
                // kept here; with details, also those of content whose details come first.
                val coming =
                    if (ItemKind.Details in kinds) details.mapTo(mutableSetOf()) { it.hint } else emptySet()
                val previews =
                    available
                        .filter { item ->
                            val hint = item.hint
                            item.kind == ItemKind.Preview && hint in listed && hint !in holdings.previews &&
                                (hint in holdings.kept || hint in coming) &&
                                (listed[hint] ?: Long.MIN_VALUE) >= previewsSince
                        }.distinctBy { it.id }
                (if (ItemKind.Details in kinds) details else emptyList()) +
                    (if (ItemKind.Preview in kinds) previews else emptyList())
            }

        fun wanted(previewsSince: Long, kinds: Set<ItemKind>): List<SyncStore.Item> = wanted[previewsSince to kinds]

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
        /**
         * How old a view may be when Upload packs or Details reads originals: what another
         * device packed since would otherwise be sent or downloaded again.
         */
        val FRESH: Duration = Duration.ofMinutes(15)

        /**
         * An ask that couldn't be answered counts, so a stage asks at most once per [FRESH] while
         * Choices can't run.
         */
        fun fresh(read: Instant?, asked: Instant?, now: Instant): Boolean {
            val since = listOfNotNull(read, asked).maxOrNull() ?: return false
            return Duration.between(since, now) < FRESH
        }
    }
}
