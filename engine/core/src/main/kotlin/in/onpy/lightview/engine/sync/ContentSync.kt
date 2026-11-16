// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.backup.BackupLevel
import `in`.onpy.lightview.engine.backup.LibraryBackup
import `in`.onpy.lightview.engine.budget.DownloadBudget
import `in`.onpy.lightview.engine.io.readBytesUpTo
import `in`.onpy.lightview.engine.io.toHex
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.user.UserData
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.DigestOutputStream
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
    /** What the packs mean to this device, shared by the stages that ask. */
    private val view: PackView = PackView(store, backup),
    private val signer: DeviceKeys? = null,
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
    fun wanted(previewsSince: Long, also: Set<String> = emptySet()): List<SyncStore.Item> =
        view.now(key).wanted(previewsSince, also)

    /** Reading their details from originals waits for fetching, so nothing is downloaded twice. */
    fun covered(): Set<String> = view.now(key).covered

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
        val files = view.now(key).packFiles
        val packs = store.packs().associateBy { it.name.name }
        var damaged = 0
        var done = 0
        val merging = Merging()
        progress(0, wanted.size)
        // Details first: a preview merges only into content kept already.
        val byPack = wanted.groupBy { it.kind to it.pack }.entries.sortedBy { it.key.first }
        for ((group, items) in byPack) {
            val pack = group.second
            val fileId = files.getValue(pack)
            // Packs aren't signed (never read whole): the signed index's MD5 must be Drive's own
            // for the file, which no one sets, so a pack written over behind its index is refused,
            // and so is one Drive gives none for. One gone is read from elsewhere below.
            if (data.file(fileId)?.let { it.md5 == null || it.md5 != packs.getValue(pack).md5 } == true) {
                items.forEach { store.itemUnreadable(it.id, pack) }
                damaged += items.size
                done += items.size
                progress(done, wanted.size)
                continue
            }
            for (span in spans(items, packs.getValue(pack).bytes)) {
                if (stopped()) return Report(merging.done(), damaged = damaged, stopped = true)
                val length = span.range.last - span.range.first + 1
                if (!budget.spend(length)) return Report(merging.done(), damaged = damaged, budgetSpent = true)
                val stream =
                    try {
                        data.open(fileId, span.range)
                    } catch (e: SourceException) {
                        // Gone since its index was read: its items are taken from elsewhere, or read from originals.
                        if (e.error != SourceError.NotFound) throw e
                        null
                    }
                // Items are read one at a time as they arrive, so a span is never held whole.
                stream.use { input ->
                    var at = span.range.first
                    for (item in span.items) {
                        val sealed = input?.let { sealedAt(it, item.start - at, item.length) }
                        at = item.start + item.length
                        val plain = sealed?.let { key.openItem(pack, item.id, it) }
                        if (plain == null) {
                            store.itemUnreadable(item.id, pack)
                            damaged++
                        } else {
                            merging.add(item, plain)
                        }
                    }
                }
            }
            merging.flush()
            done += items.size
            progress(done, wanted.size)
        }
        return Report(merging.done(), damaged = damaged)
    }

    private fun sealedAt(input: InputStream, gap: Long, length: Long): ByteArray? {
        if (length > MAX_ITEM) return null
        var skip = gap
        while (skip > 0) {
            val skipped = input.skip(skip)
            if (skipped <= 0) {
                if (input.read() < 0) return null
                skip--
            } else {
                skip -= skipped
            }
        }
        return input.readBytesUpTo(length.toInt()).takeIf { it.size.toLong() == length }
    }

    /** Merged a few MiB at a time, so a pack's worth is never held at once. */
    private inner class Merging {
        private val items = mutableListOf<Pair<SyncStore.Item, ByteArray>>()
        private var bytes = 0L
        private var received = 0

        fun add(item: SyncStore.Item, plain: ByteArray) {
            items += item to plain
            bytes += plain.size
            if (bytes >= MERGE_BYTES) flush()
        }

        fun flush() {
            if (items.isEmpty()) return
            received += backup.mergeItems(items.map { it.second })
            items.forEach { store.itemHere(it.first.id) }
            items.clear()
            bytes = 0
        }

        fun done(): Int {
            flush()
            return received
        }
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

    fun toUpload(level: BackupLevel): Int = view.now(key).toUpload(level)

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
        val view = view.now(key)
        val todo =
            items.sources.flatMap { source ->
                listOfNotNull(
                    ItemKind.Details.takeIf { !view.carries(source.fingerprint.hex, it) },
                    ItemKind.Preview.takeIf {
                        level == BackupLevel.Complete && source.previewMade && !view.carries(source.fingerprint.hex, it)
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
                try {
                    if (built.items.isEmpty()) {
                        sent += built.skipped
                        continue
                    }
                    if (!budget.spend(built.size)) return Report(sent = sent, budgetSpent = true)
                    val name = key.nameOf(pack.name)
                    val fileId = data.create(name, built.file, key.propertiesOf(FileKind.Pack, name))
                    if (data.file(fileId)?.md5 != built.md5) {
                        // Not what was sent: never listed, so never counted on.
                        data.delete(fileId)
                        return Report(sent = sent, damaged = 1)
                    }
                    val index = PackIndex(pack, built.size, built.md5, clock.instant(), built.items)
                    val indexLogical = Logical.index(stream, pack.n)
                    val indexId = data.createSealed(key, indexLogical, index.encode(), signer)
                    store.sawFile(AppDataFile(fileId, name, built.size), FileKind.Pack)
                    store.sawFile(AppDataFile(indexId, key.nameOf(indexLogical.name), 0), FileKind.Index)
                    store.sawIndex(indexId, index, here = true)
                    sent += built.items.size + built.skipped
                    progress(sent, todo.size)
                } finally {
                    built.file.delete()
                }
            }
        }
        return Report(sent = sent)
    }

    private class Built(val file: File, val size: Long, val md5: String, val items: List<IndexedItem>, val skipped: Int)

    /** Written to a temporary file with its MD5 taken on the way, so only one item is in memory. */
    private fun build(
        pack: Logical,
        left: ArrayDeque<Pair<LibraryBackup.ItemSource, ItemKind>>,
        items: LibraryBackup.Items,
    ): Built {
        val file = File.createTempFile("pack", null)
        try {
            val digest = MessageDigest.getInstance("MD5")
            val indexed = mutableListOf<IndexedItem>()
            var skipped = 0
            var size = 0L
            DigestOutputStream(BufferedOutputStream(FileOutputStream(file)), digest).use { out ->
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
                    if (indexed.isNotEmpty() && size + sealed.size > packBytes) break
                    left.removeFirst()
                    indexed +=
                        IndexedItem(
                            id,
                            source.fingerprint.hex,
                            kind,
                            kind.version,
                            size,
                            sealed.size.toLong(),
                            source.month,
                            source.hint,
                        )
                    out.write(sealed)
                    size += sealed.size
                }
                val padded = ((size + PAD - 1) / PAD).coerceAtLeast(1) * PAD
                val zeros = ByteArray(minOf(PAD.toLong(), padded - size).toInt())
                while (size < padded) {
                    val n = minOf(zeros.size.toLong(), padded - size).toInt()
                    out.write(zeros, 0, n)
                    size += n
                }
            }
            return Built(file, size, digest.digest().toHex(), indexed, skipped)
        } catch (e: Throwable) {
            file.delete()
            throw e
        }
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

        private const val MERGE_BYTES = 4L shl 20

        /** No item is larger than a pack's target and a little: one claiming more is refused unread. */
        private const val MAX_ITEM = 2 * PACK_BYTES
    }
}
