// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.backup.BackupLevel
import `in`.onpy.lightview.engine.backup.LibraryBackup
import `in`.onpy.lightview.engine.budget.DownloadBudget
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.user.UserData
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.time.Clock

/**
 * Keeps what devices keep (details, and previews at Complete) in Drive's app data as items
 * in packs, so a new device or a reinstall takes them from
 * there instead of downloading originals.
 *
 * - **Items** hold one content's details or preview, each sealed on its own, and are
 *   named by an ID every device computes alike ([DataKey.itemId]), so what Drive carries
 *   is known by ID.
 * - **Packs** (`pack/<stream>/<n>`) hold items of one kind and capture month, up to about
 *   [PACK_BYTES], padded to a whole MiB; each has an **index** (`idx/<stream>/<n>`) that
 *   every device reads once ([ChoiceSync]) and keeps ([SyncStore]).
 * - **Fetching** takes only what this device lacks of what it keeps: details of the files
 *   it lists, and previews within its preview scope ([wanted]), by range reads, merged as a
 *   file restore merges contents. A device that takes previews only when opened downloads
 *   none. Details of a file an index covers are left to fetching ([covered]).
 * - **Uploading** sends what this device keeps at its level that no live pack carries,
 *   verifies each pack's MD5 against Drive's own, then writes its index.
 *
 * Packs both ways count against the daily limit ([DownloadBudget.spend]): a run stops at the
 * first that doesn't fit, and the next goes on from there. Failures to reach Drive are
 * [SourceException]s; what was done before one stays done.
 */
class ContentSync(
    private val data: AppData,
    private val key: DataKey,
    private val user: UserData,
    private val store: SyncStore,
    private val backup: LibraryBackup,
    private val budget: DownloadBudget,
    private val clock: Clock,
    private val packBytes: Long = PACK_BYTES,
) {
    /**
     * What a run did: contents put back from Drive ([received]) and items sent ([sent]),
     * items or packs refused ([damaged]); [stopped] when cancelled, [budgetSpent] when it
     * stopped at the daily limit; [heldBack] names a device of an older build that keeps this
     * device from sending anything ([SyncStore.holdingBack]).
     */
    data class Report(
        val received: Int = 0,
        val sent: Int = 0,
        val damaged: Int = 0,
        val stopped: Boolean = false,
        val budgetSpent: Boolean = false,
        val heldBack: String? = null,
    )

    /**
     * The items this device lacks of what it keeps, one per ID, details before previews: the
     * details of every file it lists that it keeps nothing of, and the previews of those
     * taken since [previewsSince] (epoch millis as local time; [Long.MAX_VALUE] for none),
     * besides [also] (item IDs a restore asks for, of files it lists). Only items in live packs
     * Drive still has are wanted; an item that couldn't be opened is read from elsewhere.
     */
    fun wanted(previewsSince: Long, also: Set<String> = emptySet()): List<SyncStore.Item> {
        val listed = backup.listedContents()
        val holdings = backup.holdings()
        val available = available()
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
        return details + previews
    }

    /**
     * The content keys of listed files whose details an index lists and this device has yet
     * to fetch: reading their details from originals waits for fetching, so nothing is
     * downloaded twice. One that can't be fetched (its item unreadable, its pack gone) is
     * read from its original as any other.
     */
    fun covered(): Set<String> {
        val kept = backup.holdings().kept
        return available()
            .filter { it.kind == ItemKind.Details }
            .mapNotNullTo(mutableSetOf()) { it.hint?.takeIf { hint -> hint !in kept } }
    }

    /** Items this device can fetch: not here yet, readable, in a pack not condemned whose file Drive has. */
    private fun available(): List<SyncStore.Item> {
        val condemned = condemned()
        val files = packFiles()
        return store.items().filter { !it.here && !it.unreadable && it.pack !in condemned && it.pack in files }
    }

    /** The Drive ID of every pack whose index was read and whose file Drive has, by logical name. */
    private fun packFiles(): Map<String, String> =
        store.packs().mapNotNull { p -> store.fileNamed(key.nameOf(p.name.name))?.let { p.name.name to it } }.toMap()

    /** Packs their writers mean to delete: nothing new is taken from them. */
    private fun condemned(): Set<String> =
        store.peers().flatMapTo(mutableSetOf()) { peer ->
            peer.entry
                ?.condemned
                .orEmpty()
                .map { it.pack }
        }

    /**
     * Fetches what [wanted] gives, within the daily limit: a pack's wanted items by range
     * reads (neighbours in one), or the whole pack when most of it is wanted.
     *
     * @param progress items fetched of those wanted.
     * @param stopped asked before each read; true ends the run there, keeping what it did.
     */
    fun fetch(
        previewsSince: Long,
        also: Set<String> = emptySet(),
        progress: (done: Int, total: Int) -> Unit = { _, _ -> },
        stopped: () -> Boolean = { false },
    ): Report {
        val wanted = wanted(previewsSince, also)
        val files = packFiles()
        val sizes = store.packs().associate { it.name.name to it.bytes }
        var received = 0
        var damaged = 0
        var done = 0
        progress(0, wanted.size)
        // Details first: a preview merges only into content kept already.
        val byPack = wanted.groupBy { it.kind to it.pack }.entries.sortedBy { it.key.first }
        for ((group, items) in byPack) {
            val pack = group.second
            val fileId = files.getValue(pack)
            val opened = mutableListOf<Pair<SyncStore.Item, ByteArray>>()
            for (span in spans(items, sizes.getValue(pack))) {
                if (stopped()) return Report(received, damaged = damaged, stopped = true)
                val length = span.range.last - span.range.first + 1
                if (!budget.spend(length)) return Report(received, damaged = damaged, budgetSpent = true)
                val bytes =
                    try {
                        data.read(fileId, span.range)
                    } catch (e: SourceException) {
                        // Gone since its index was read: its items are taken from elsewhere, or read from originals.
                        if (e.error != SourceError.NotFound) throw e
                        null
                    }
                for (item in span.items) {
                    val at = (item.start - span.range.first).toInt()
                    val plain =
                        bytes
                            ?.takeIf { at + item.length <= it.size }
                            ?.let { key.openItem(pack, item.id, it.copyOfRange(at, at + item.length.toInt())) }
                    if (plain == null) {
                        store.itemUnreadable(item.id, pack)
                        damaged++
                    } else {
                        opened += item to plain
                    }
                }
            }
            received += backup.mergeItems(opened.map { it.second })
            opened.forEach { store.itemHere(it.first.id) }
            done += items.size
            progress(done, wanted.size)
        }
        return Report(received, damaged = damaged)
    }

    private class Span(val range: LongRange, val items: List<SyncStore.Item>)

    /** The reads that bring [items] of a pack of [packSize] bytes: neighbours in one, or the whole pack when most is wanted. */
    private fun spans(items: List<SyncStore.Item>, packSize: Long): List<Span> {
        val sorted = items.sortedBy { it.start }
        if (sorted.sumOf { it.length } > packSize * WHOLE_PACK_PERCENT / 100) {
            return listOf(Span(0L until sorted.maxOf { it.start + it.length }, sorted))
        }
        val spans = mutableListOf<Span>()
        var current = mutableListOf(sorted.first())
        for (item in sorted.drop(1)) {
            val last = current.last()
            if (item.start == last.start + last.length) {
                current += item
            } else {
                spans += spanOf(current)
                current = mutableListOf(item)
            }
        }
        spans += spanOf(current)
        return spans
    }

    private fun spanOf(items: List<SyncStore.Item>) =
        Span(items.first().start until items.last().start + items.last().length, items)

    /**
     * Items this device keeps at [level] that no live pack carries: their count is the Upload
     * stage's work. Nothing at [BackupLevel.Data].
     */
    fun toUpload(level: BackupLevel): Int {
        if (level == BackupLevel.Data) return 0
        val carried = carried()
        val holdings = backup.holdings()
        return holdings.kept.entries.sumOf { (key, fingerprint) ->
            val details = if (itemId(fingerprint.hex, ItemKind.Details) in carried) 0 else 1
            val preview =
                if (level == BackupLevel.Complete && key in holdings.previews &&
                    itemId(fingerprint.hex, ItemKind.Preview) !in carried
                ) {
                    1
                } else {
                    0
                }
            details + preview
        }
    }

    /** Item IDs a live pack carries: in an index read, readable, in a pack not condemned. */
    private fun carried(): Set<String> {
        val condemned = condemned()
        return store.items().filter { !it.unreadable && it.pack !in condemned }.mapTo(mutableSetOf()) { it.id }
    }

    /**
     * Uploads what no live pack carries at [level] as packs within the daily limit: details
     * at [BackupLevel.Details], details and previews at Complete. Each pack is checked
     * against Drive's MD5 of it before its index goes up; one that doesn't match is deleted
     * and the run stops. Runs after [ChoiceSync.run], which starts this device's stream and
     * reads the indexes. Nothing is sent while a device of an older build is in use.
     *
     * @param progress items sent of those to send.
     * @param stopped asked before each pack; true ends the run there, keeping what it did.
     */
    fun upload(
        level: BackupLevel,
        progress: (done: Int, total: Int) -> Unit = { _, _ -> },
        stopped: () -> Boolean = { false },
    ): Report {
        require(level != BackupLevel.Data) { "Nothing to upload beside choices" }
        store.holdingBack(clock.instant())?.let { return Report(heldBack = it.name) }
        val stream = stream()
        val items = backup.items()
        val carried = carried()
        val todo =
            items.sources.flatMap { source ->
                listOfNotNull(
                    ItemKind.Details.takeIf { itemId(source.fingerprint.hex, it) !in carried },
                    ItemKind.Preview.takeIf {
                        level == BackupLevel.Complete && source.previewMade &&
                            itemId(source.fingerprint.hex, it) !in carried
                    },
                ).map { source to it }
            }
        var sent = 0
        progress(0, todo.size)
        for (group in todo.groupBy { it.second to it.first.month }.values) {
            val left = ArrayDeque(group)
            while (left.isNotEmpty()) {
                if (stopped()) return Report(sent = sent, stopped = true)
                // Checked before building one: a pack that can't go today isn't made.
                if (budget.roomToday() < minOf(packBytes, PACK_BYTES)) return Report(sent = sent, budgetSpent = true)
                val pack = Logical.pack(stream, store.nextPack())
                val built = build(pack, left, items)
                if (built.items.isEmpty()) {
                    sent += built.skipped
                    continue
                }
                val bytes = built.bytes
                if (!budget.spend(bytes.size.toLong())) return Report(sent = sent, budgetSpent = true)
                val name = key.nameOf(pack.name)
                val fileId = data.create(name, bytes, key.propertiesOf(FileKind.Pack, name))
                val md5 = md5(bytes)
                if (data.file(fileId)?.md5 != md5) {
                    // Not what was sent: never listed, so never counted on.
                    data.delete(fileId)
                    return Report(sent = sent, damaged = 1)
                }
                val index = PackIndex(pack, bytes.size.toLong(), md5, clock.instant(), built.items)
                val indexLogical = Logical.index(stream, pack.n)
                val indexId = data.createSealed(key, indexLogical, index.encode())
                store.sawFile(AppDataFile(fileId, name, bytes.size.toLong()), FileKind.Pack)
                store.sawFile(AppDataFile(indexId, key.nameOf(indexLogical.name), 0), FileKind.Index)
                store.sawIndex(indexId, index, here = true)
                sent += built.items.size + built.skipped
                progress(sent, todo.size)
            }
        }
        return Report(sent = sent)
    }

    /** A pack built: its bytes, what it holds, and items left out as their data was gone. */
    private class Built(val bytes: ByteArray, val items: List<IndexedItem>, val skipped: Int)

    /**
     * Seals items from [left] into [pack] while they fit in [packBytes] (one larger item goes
     * alone), taking them off [left], then pads the pack to a whole MiB.
     */
    private fun build(
        pack: Logical,
        left: ArrayDeque<Pair<LibraryBackup.ItemSource, ItemKind>>,
        items: LibraryBackup.Items,
    ): Built {
        val out = ByteArrayOutputStream()
        val indexed = mutableListOf<IndexedItem>()
        var skipped = 0
        while (left.isNotEmpty()) {
            val (source, kind) = left.first()
            val plain =
                when (kind) {
                    ItemKind.Details -> items.details(source)
                    ItemKind.Preview -> items.preview(source)
                }
            if (plain == null) {
                left.removeFirst()
                skipped++
                continue
            }
            val id = itemId(source.fingerprint.hex, kind)
            val sealed = key.sealItem(pack.name, id, plain)
            if (indexed.isNotEmpty() && out.size() + sealed.size > packBytes) break
            left.removeFirst()
            indexed +=
                IndexedItem(
                    id,
                    source.fingerprint.hex,
                    kind,
                    kind.version,
                    out.size().toLong(),
                    sealed.size.toLong(),
                    source.month,
                    source.hint,
                )
            out.write(sealed)
        }
        val padded = out.toByteArray().let { it.copyOf(((it.size + PAD - 1) / PAD).coerceAtLeast(1) * PAD) }
        return Built(padded, indexed, skipped)
    }

    private fun itemId(fingerprint: String, kind: ItemKind) = key.itemId(fingerprint, kind.wire, kind.version)

    private fun stream(): String =
        user.syncState().stream.also {
            require(it.isNotEmpty()) { "Choices sync first, which starts this device's stream" }
        }

    companion object {
        /** A pack's target: a month of details fits one, a month of previews two. */
        const val PACK_BYTES = 32L shl 20

        /** Packs are padded to a multiple of this, so sizes say little. */
        private const val PAD = 1 shl 20

        /** A pack this much wanted is read whole rather than by parts. */
        private const val WHOLE_PACK_PERCENT = 60

        fun md5(bytes: ByteArray): String =
            MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
