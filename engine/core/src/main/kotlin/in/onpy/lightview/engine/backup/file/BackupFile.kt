// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup.file
import `in`.onpy.lightview.engine.backup.file.BackupFile.Refused
import `in`.onpy.lightview.engine.backup.file.BackupFile.Restored
import `in`.onpy.lightview.engine.backup.keys.BackupKey
import `in`.onpy.lightview.engine.backup.keys.BackupKeys
import `in`.onpy.lightview.engine.backup.keys.NewPassphrase
import `in`.onpy.lightview.engine.backup.keys.Passphrase
import `in`.onpy.lightview.engine.backup.keys.PassphraseRead
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.common.readBytesUpTo
import `in`.onpy.lightview.engine.data.choices.Choices
import `in`.onpy.lightview.engine.data.choices.MergeReport
import `in`.onpy.lightview.engine.data.db.TableChanges
import `in`.onpy.lightview.engine.data.identity.ContentKey
import `in`.onpy.lightview.engine.data.identity.Fingerprint
import `in`.onpy.lightview.engine.data.kept.BackupBytes
import `in`.onpy.lightview.engine.data.kept.KeptContents
import `in`.onpy.lightview.engine.data.kept.KeptStore
import `in`.onpy.lightview.engine.data.kept.PreviewFiles
import `in`.onpy.lightview.engine.kept.db.Master
import `in`.onpy.lightview.engine.library.previews.MASTER_KEPT
import `in`.onpy.lightview.engine.source.FolderKind
import `in`.onpy.lightview.engine.user.db.Problem_ignored
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.OutputStream
import java.time.Clock
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** The backup file the user writes and restores, and its passphrase. Blocks: call off the main thread. */
class BackupFile internal constructor(
    private val keys: BackupKeys,
    private val writer: BackupWriter,
    private val merger: BackupMerger,
    private val passphraseChanged: (NewPassphrase) -> Unit,
    private val passphraseShown: () -> Unit,
) {
    fun newPassphrase(): Passphrase = keys.newPassphrase()

    fun hasPassphrase(): Boolean = keys.hasPassphrase()

    /** Backup files made before still need the old passphrase. */
    fun setPassphrase() {
        passphraseChanged(keys.setPassphrase() ?: return)
    }

    fun passphrase(): PassphraseRead = keys.passphrase().also { if (it is PassphraseRead.Known) passphraseShown() }

    fun passphraseKnown(): Boolean = keys.passphraseKnown()

    fun sizes(): Map<BackupLevel, Long> = writer.sizes()

    /**
     * Null when [encrypt] is asked and no passphrase is set. The key, read once here, decides both the cipher and
     * the crypt checks, and never leaves the engine.
     */
    fun writing(encrypt: Boolean): Writing? {
        val key = if (encrypt) keys.kept() ?: return null else null
        return Writing(key)
    }

    fun inspect(input: InputStream, passphrase: Passphrase?): Inspected =
        when (val plain = keys.open(input, passphrase)) {
            is Plain.Shut -> {
                plain.refused
            }

            is Plain.Open -> {
                try {
                    when (val decoded = readManifest(ZipInputStream(BufferedInputStream(plain.stream)))) {
                        is BackupManifest.Decoded.Valid -> Inspected.Backup(decoded.manifest)
                        is BackupManifest.Decoded.Invalid -> Refused.Invalid(decoded.refusal)
                    }
                } catch (_: ZipException) {
                    Refused.Invalid(BackupRefusal.Damaged)
                }
            }
        }

    /** A key the file needed is kept only once the file merged, never on a refusal. */
    fun restore(input: InputStream, passphrase: Passphrase?): Restored =
        when (val plain = keys.open(input, passphrase)) {
            is Plain.Shut -> plain.refused
            is Plain.Open -> merger.restore(plain.stream).also { if (it is Restored.Merged) plain.adopt() }
        }

    inner class Writing internal constructor(private val key: BackupKey?) {
        fun write(
            out: OutputStream,
            level: BackupLevel,
            appVersion: String,
            device: String,
            progress: (done: Int, total: Int) -> Unit,
        ): BackupManifest = writer.write(out, level, appVersion, device, key, progress)
    }

    sealed interface Inspected {
        data class Backup(val manifest: BackupManifest) : Inspected
    }

    sealed interface Restored {
        data class Merged(val choices: MergeReport, val contents: Int, val skipped: Int) : Restored
    }

    sealed interface Refused :
        Inspected,
        Restored {
        data class Invalid(val refusal: BackupRefusal) : Refused

        data object Locked : Refused

        data object WrongPassphrase : Refused
    }
}

/** A backup never holds the catalog, which listing the folders rebuilds. */
internal class BackupWriter(
    private val catalog: CatalogDatabase,
    private val kept: KeptStore,
    private val choices: Choices,
    private val previews: PreviewFiles,
    private val clock: Clock,
) {
    fun sizes(): Map<BackupLevel, Long> {
        val ops = choices.log.ops().size
        val totals = kept.contents.backupBytes()
        return BackupLevel.entries.associateWith { bytes(it, ops, totals, tiles(it, made(it))) }
    }

    private fun bytes(level: BackupLevel, ops: Int, totals: BackupBytes, tiles: Map<String, Tile>): Long {
        val choices = ops.toLong() * OP_BYTES
        if (level == BackupLevel.Data) return choices
        val previews = if (level == BackupLevel.Complete) totals.previews else 0
        return choices + totals.details + previews + tiles.entries.sumOf { (key, tile) -> tile.file(key).length() }
    }

    /**
     * A preview or thumbnail whose file disappears halfway is left out, so the manifest's counts
     * may be a little high. Without a [key] the file is plain and leaves out folders' crypt checks:
     * anyone who finds it could test rclone passwords against one offline. Closes [out] only when it encrypts.
     */
    fun write(
        out: OutputStream,
        level: BackupLevel,
        appVersion: String,
        device: String,
        key: BackupKey?,
        progress: (done: Int, total: Int) -> Unit,
    ): BackupManifest {
        val sink = key?.let { BackupCipher.encrypting(out, it) } ?: out
        val ops = choices.log.ops(cryptChecks = key != null)
        val contents = if (level == BackupLevel.Data) emptyList() else kept.contents.all()
        val plan = plan(level)
        val ids = contents.map { it.first }.toSet()
        val manifest =
            BackupManifest.new(
                createdAt = clock.instant(),
                appVersion = appVersion,
                device = device,
                level = level,
                folders = catalog.backupFolders(),
                counts =
                    BackupCounts(
                        ops = ops.size,
                        contents = contents.size,
                        thumbnails = plan.thumbnails.keys.count { it in ids },
                        previews = plan.previews,
                    ),
                bytes = bytes(level, ops.size, kept.contents.backupBytes(), plan.thumbnails),
            )
        val zip = ZipOutputStream(sink.buffered(BUFFER))
        zip.deflated(MANIFEST, manifest.encode().toByteArray())
        zip.deflated(CHOICES, ChoiceLogFile.encode(ops).toByteArray())
        progress(0, contents.size)
        var written = 0
        for (chunk in contents.chunked(READ_BATCH)) {
            val data = kept.contents.keptOf(chunk.map { it.first })
            for ((id, fingerprint) in chunk) {
                writeContent(zip, id, fingerprint, data.getValue(id), plan)
                progress(++written, contents.size)
            }
        }
        zip.finish()
        zip.flush()
        if (key != null) sink.close()
        return manifest
    }

    private fun plan(level: BackupLevel): Plan {
        val made = made(level)
        return Plan(
            level = level,
            files = if (level == BackupLevel.Data) emptyMap() else catalog.listedFiles(),
            ignored = choices.problems.ignored().groupBy({ it.content_key }, { it.stage }),
            thumbnails = tiles(level, made),
            previews = made.size,
        )
    }

    private class Plan(
        val level: BackupLevel,
        val files: Map<String, ContentRecord.File>,
        val ignored: Map<String, List<String>>,
        val thumbnails: Map<String, Tile>,
        val previews: Int,
    )

    private inner class Tile(val tier: String, val version: Long) {
        fun file(key: String): File = previews.thumbnail(key, tier, version)
    }

    /** The contents whose made preview [level] carries. */
    private fun made(level: BackupLevel): Set<String> =
        if (level == BackupLevel.Complete) kept.contents.madeMasterIds() else emptySet()

    /** Rebuilt from the preview when the backup has one, so carried only without it. */
    private fun tiles(level: BackupLevel, made: Set<String>): Map<String, Tile> {
        if (level == BackupLevel.Data) return emptyMap()
        return catalog.backupQueries
            .tiles()
            .executeAsList()
            .filter { it.content_key !in made }
            .associate { it.content_key to Tile(it.thumb_tier!!, it.thumb_version!!) }
    }

    private fun writeContent(
        zip: ZipOutputStream,
        id: String,
        fingerprint: Fingerprint,
        data: KeptContents.Kept,
        plan: Plan,
    ): Boolean {
        val dump = data.dump
        val master = data.master
        val previewFile =
            master?.takeIf { it.failure == null && plan.level == BackupLevel.Complete }?.let {
                readOrNull(
                    previews.master(id),
                )
            }
        val tile = plan.thumbnails[id]?.takeIf { previewFile == null }
        val thumbnail = tile?.let { readOrNull(it.file(id)) }
        val record =
            ContentRecord(
                fingerprint = fingerprint,
                size = ContentKey.sizeOf(id),
                file = plan.files[id],
                tags = dump?.let { ContentRecord.Tags(it.extractor_version, it.error) },
                thumbnail = thumbnail?.let { ContentRecord.Thumbnail(tile.tier, tile.version) },
                // A failure is carried at every level, so a restore does not download the original only to fail again.
                preview =
                    master?.takeIf { it.failure != null || previewFile != null }?.let {
                        ContentRecord.Preview(it.master_version, it.decoder_version, it.width, it.height, it.failure)
                    },
                ignored = plan.ignored[id].orEmpty().toSet(),
            )
        val dir = "$CONTENT${fingerprint.hex}/"
        zip.deflated("$dir$RECORD", record.encode().toByteArray())
        dump?.let { zip.stored("$dir$TAGS", it.tags) }
        thumbnail?.let { zip.stored("$dir$THUMBNAIL", it) }
        previewFile?.let { zip.stored("$dir$PREVIEW", it) }
        return previewFile != null
    }

    /**
     * @property month `yyyy-MM`, or `unknown` without a date.
     * @property hint the content key a device listing the same file gives it; null when no listed file has it.
     */
    data class ItemSource(
        val key: String,
        val fingerprint: Fingerprint,
        val month: String,
        val hint: String?,
        val previewMade: Boolean,
    )

    inner class Items {
        // Tiles always go with the details: a device that takes no previews could not make them.
        private val plan = plan(BackupLevel.Details)

        val sources: List<ItemSource> =
            run {
                val taken = catalog.listedContents()
                val made = kept.contents.madeMasterIds()
                kept.contents.all().map { (key, fingerprint) ->
                    ItemSource(
                        key,
                        fingerprint,
                        monthOf(taken[key]),
                        plan.files[key]?.let { ContentKey.of(it.id, ContentKey.sizeOf(key), it.modifiedAt) },
                        key in made,
                    )
                }
            }

        fun details(source: ItemSource): ByteArray {
            val data = kept.contents.keptOf(listOf(source.key)).getValue(source.key)
            return zipOf { writeContent(it, source.key, source.fingerprint, data, plan) }
        }

        /** Null when the preview file is gone. */
        fun preview(source: ItemSource): ByteArray? {
            val master = kept.master(source.key)?.takeIf { it.failure == null } ?: return null
            val bytes = readOrNull(previews.master(source.key)) ?: return null
            val record =
                ContentRecord(
                    fingerprint = source.fingerprint,
                    size = ContentKey.sizeOf(source.key),
                    file = plan.files[source.key],
                    preview =
                        ContentRecord.Preview(
                            master.master_version,
                            master.decoder_version,
                            master.width,
                            master.height,
                            null,
                        ),
                )
            val dir = "$CONTENT${source.fingerprint.hex}/"
            return zipOf { zip ->
                zip.deflated("$dir$RECORD", record.encode().toByteArray())
                zip.stored("$dir$PREVIEW", bytes)
            }
        }
    }
}

/**
 * Keeps each content's data under the key of the file its record names, so a file listed at the same
 * place finds it with no read, and a moved one finds it by fingerprint after its first-block read.
 */
internal class BackupMerger(
    private val catalog: CatalogDatabase,
    private val kept: KeptStore,
    private val choices: Choices,
    private val previews: PreviewFiles,
    private val clock: Clock,
) {
    /** Each batch is one transaction, so a restore stopped part-way keeps what it merged and a rerun finishes it. */
    fun restore(input: InputStream): Restored {
        val zip = ZipInputStream(BufferedInputStream(input, BUFFER))
        try {
            (readManifest(zip) as? BackupManifest.Decoded.Invalid)?.let { return Refused.Invalid(it.refusal) }
            if (zip.nextEntry?.name != CHOICES) return Refused.Invalid(BackupRefusal.Incomplete)
            val choices =
                when (val decoded = ChoiceLogFile.decode(zip.readBytes().decodeToString(), ChoiceLogFile.OLDEST_FILE)) {
                    is ChoiceLogFile.Decoded.Invalid -> {
                        return Refused.Invalid(decoded.refusal)
                    }

                    is ChoiceLogFile.Decoded.Valid -> {
                        choices.mergeLog(decoded.ops).let {
                            it.copy(
                                skipped =
                                    it.skipped + decoded.skipped,
                            )
                        }
                    }
                }
            val merged = mergeContents(listOf(zip).iterator(), withPreviews = true)
            return Restored.Merged(choices, merged.restored, merged.skipped)
        } catch (_: ZipException) {
            return Refused.Invalid(BackupRefusal.Damaged)
        }
    }

    class MergedContents(val restored: Int, val skipped: Int)

    fun mergeContents(zips: Iterator<ZipInputStream>, withPreviews: Boolean): MergedContents {
        var restored = 0
        var skipped = 0
        val batch = mutableListOf<Content>()
        var batchBytes = 0L

        fun flush() {
            restored += merge(batch)
            batch.clear()
            batchBytes = 0
        }
        var current: Content? = null
        for (zip in zips) {
            current?.let(batch::add)
            current = null
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = entry.name
                if (!name.startsWith(CONTENT)) continue
                val (hex, part) =
                    name
                        .removePrefix(CONTENT)
                        .split('/', limit = 2)
                        .let { it[0] to it.getOrElse(1) { "" } }
                if (part == RECORD) {
                    current?.let(batch::add)
                    if (batch.size >= BATCH || batchBytes >= BATCH_BYTES) flush()
                    current =
                        ContentRecord
                            .decode(zip.readBytes().decodeToString())
                            ?.takeIf { it.fingerprint.hex == hex }
                            ?.let(::Content)
                    if (current == null) skipped++
                    continue
                }
                val content = current?.takeIf { it.record.fingerprint.hex == hex } ?: continue
                when (part) {
                    TAGS -> {
                        content.tags = zip.readBytes().also { batchBytes += it.size }
                    }

                    THUMBNAIL -> {
                        content.thumbnail = zip.readBytes().also { batchBytes += it.size }
                    }

                    PREVIEW -> {
                        if (withPreviews) content.preview = zip.readBytes().also { batchBytes += it.size }
                    }
                }
            }
        }
        current?.let(batch::add)
        flush()
        return MergedContents(restored, skipped)
    }

    private class Content(val record: ContentRecord) {
        var tags: ByteArray? = null
        var thumbnail: ByteArray? = null
        var preview: ByteArray? = null
    }

    /** Files first, then rows, so a row always names a complete file. */
    private fun merge(batch: List<Content>): Int {
        if (batch.isEmpty()) return 0
        val now = clock.millis()
        val ids = kept.contents.idsFor(batch.map { it.record.fingerprint })
        val keptAs = batch.associateWith { ids[it.record.fingerprint] }
        // A preview item alone (no tags) only adds to content kept already.
        val keyed =
            batch
                .filter { keptAs[it] == null && it.record.tags != null }
                .map { keyFor(it.record) to it }
        for ((key, content) in keyed) {
            content.preview?.let { previews.write(previews.master(key), it) }
            content.thumbnail?.let { bytes ->
                content.record.thumbnail?.let { previews.write(previews.thumbnail(key, it.tier, it.version), bytes) }
            }
        }
        kept.contents.restore(keyed.map { (key, content) -> restoredData(key, content) }, now)
        // A preview for content kept already without a made one (a pack sent once it was made).
        val previewed = mutableListOf<String>()
        val masters = kept.masters(keptAs.filterKeys { it.preview != null }.values.filterNotNull())
        for ((content, key) in keptAs) {
            val preview = content.preview ?: continue
            if (key == null || masters[key]?.let { it.failure == null } == true) continue
            val master = masterOf(key, content) ?: continue
            previews.write(previews.master(key), preview)
            kept.putMaster(master)
            previewed += key
        }
        val keys = keptAs.mapValues { (content, key) -> key ?: keyFor(content.record) }
        catalog.transaction {
            for ((key, content) in keyed) {
                content.record.thumbnail?.let { catalog.backupQueries.restoreThumbnail(key, it.version, it.tier) }
            }
            // As a fetched master is recorded: grids and estimates know it is here, and nothing downloads it.
            previewed.forEach { catalog.previewQueries.setMaster(it, MASTER_KEPT) }
        }
        // The user's word on a problem holds for content this phone kept already, too.
        choices.problems.ignore(
            batch.flatMap { content ->
                content.record.ignored.map { Problem_ignored(it, keys.getValue(content)) }
            },
        )
        return keyed.size
    }

    private fun restoredData(key: String, content: Content): KeptContents.Restored {
        val record = content.record
        return KeptContents.Restored(
            key = key,
            fingerprint = record.fingerprint,
            dump = record.tags?.let { tags -> content.tags?.let { KeptContents.Dump(tags.extractor, it, tags.error) } },
            master = masterOf(key, content),
        )
    }

    private fun masterOf(key: String, content: Content): Master? =
        content.record.preview
            ?.takeIf { it.failure != null || content.preview != null }
            ?.let {
                Master(
                    content_key = key,
                    master_version = it.version,
                    width = it.width,
                    height = it.height,
                    bytes = content.preview?.size?.toLong(),
                    source_bytes_read = 0,
                    created_at = clock.millis(),
                    failure = it.failure,
                    decoder_version = it.decoder,
                )
            }

    /** [ContentKey]'s rule, so a file at the same place finds its data with no read. */
    private fun keyFor(record: ContentRecord): String =
        record.file?.let { ContentKey.of(it.id, record.size, it.modifiedAt) }
            ?: ContentKey.restored(record.size, record.fingerprint)
}

/** Built once: [changes] keys the pack view's memo. */
internal class SyncItems(
    private val writer: BackupWriter,
    private val merger: BackupMerger,
    private val contents: KeptContents,
    private val catalog: CatalogDatabase,
) {
    fun items(): BackupWriter.Items = writer.Items()

    /** Items that aren't readable ZIPs change nothing. */
    fun mergeItems(items: List<ByteArray>): Int =
        try {
            val zips = items.map { ZipInputStream(it.inputStream()) }.iterator()
            merger.mergeContents(zips, withPreviews = true).restored
        } catch (_: ZipException) {
            0
        } catch (_: EOFException) {
            0
        }

    class Holdings(val kept: Map<String, Fingerprint>, val previews: Set<String>)

    fun holdings(): Holdings = Holdings(contents.all().toMap(), contents.madeMasterIds())

    private val listedChanges = TableChanges(catalog.backupQueries.listedContents())

    fun changes(): Long = contents.changes.count + listedChanges.count

    fun listedContents(): Map<String, Long?> = catalog.listedContents()

    fun folders(): List<BackupFolder> = catalog.backupFolders()
}

/** Taken times are epoch millis of the wall clock read as UTC. */
internal fun CatalogDatabase.listedContents(): Map<String, Long?> =
    backupQueries
        .listedContents()
        .executeAsList()
        .associate { it.content_key to it.taken }

internal fun CatalogDatabase.backupFolders(): List<BackupFolder> =
    librarySourceQueries.all().executeAsList().filter { it.on_phone == 0L }.map {
        BackupFolder(
            source = SOURCE,
            crypt = FolderKind.of(it.kind) == FolderKind.DriveCrypt,
            id = it.root,
            name = it.display_name,
        )
    }

private fun CatalogDatabase.listedFiles(): Map<String, ContentRecord.File> =
    backupQueries.listedFiles().executeAsList().associate {
        it.content_key to ContentRecord.File(SOURCE, it.locator, it.name, it.parent_path, it.modified_at)
    }

private fun zipOf(write: (ZipOutputStream) -> Unit): ByteArray {
    val out = ByteArrayOutputStream()
    ZipOutputStream(out).use(write)
    return out.toByteArray()
}

private const val MANIFEST = "manifest.json"
private const val CHOICES = "choices.json"
private const val CONTENT = "content/"
private const val RECORD = "record.json"
private const val TAGS = "tags.gz"
private const val THUMBNAIL = "thumbnail.webp"
private const val PREVIEW = "preview.webp"
private const val BUFFER = 64 * 1024
private const val BATCH = 200
private const val READ_BATCH = 64
private const val OP_BYTES = 200L
private const val MAX_MANIFEST_BYTES = 64 * 1024
private const val MONTH_CHARS = 7
private const val MAGIC_BYTES = 8

/** What a merge batch holds in memory at most, about: a few preview-sized contents past it. */
private const val BATCH_BYTES = 16L shl 20

/** Every backend is Drive today; the catalog's kinds add only whether crypt is in between. */
private const val SOURCE = "drive"

private fun readManifest(zip: ZipInputStream): BackupManifest.Decoded {
    if (zip.nextEntry?.name != MANIFEST) return BackupManifest.Decoded.Invalid(BackupRefusal.NotABackup)
    val bytes = zip.readBytesUpTo(MAX_MANIFEST_BYTES + 1)
    if (bytes.size > MAX_MANIFEST_BYTES) return BackupManifest.Decoded.Invalid(BackupRefusal.NotABackup)
    return BackupManifest.decode(bytes.decodeToString(), BackupManifest.OLDEST_FILE)
}

private fun ZipOutputStream.deflated(name: String, bytes: ByteArray) {
    putNextEntry(ZipEntry(name))
    write(bytes)
    closeEntry()
}

/** Already compressed (WebP, gzip): stored, which needs the CRC up front. */
private fun ZipOutputStream.stored(name: String, bytes: ByteArray) {
    putNextEntry(
        ZipEntry(name).apply {
            method = ZipEntry.STORED
            size = bytes.size.toLong()
            compressedSize = bytes.size.toLong()
            crc = CRC32().also { it.update(bytes) }.value
        },
    )
    write(bytes)
    closeEntry()
}

private fun monthOf(taken: Long?): String =
    taken?.let {
        java.time.Instant
            .ofEpochMilli(it)
            .toString()
            .take(MONTH_CHARS)
    } ?: "unknown"

private fun readOrNull(file: File): ByteArray? =
    try {
        file.readBytes()
    } catch (_: FileNotFoundException) {
        null
    }

private sealed interface Plain {
    /** [adopt] keeps the key only when this phone keeps none: a kept key is never swapped silently. */
    class Open(val stream: InputStream, val adopt: () -> Unit = {}) : Plain

    class Shut(val refused: Refused) : Plain
}

private fun BackupKeys.open(input: InputStream, passphrase: Passphrase?): Plain {
    val buffered = input.buffered()
    buffered.mark(MAGIC_BYTES)
    val head = buffered.readBytesUpTo(MAGIC_BYTES)
    buffered.reset()
    if (!BackupCipher.isEncrypted(head)) return Plain.Open(buffered)
    val kept = kept()
    var derived: BackupKey? = null
    val opened =
        BackupCipher.open(buffered) { salt, logN ->
            if (kept != null && kept.salt.contentEquals(salt) && kept.logN == logN) {
                kept
            } else {
                // Same passphrase under another salt: a file made before this phone rejoined.
                (passphrase ?: (passphrase() as? PassphraseRead.Known)?.passphrase)
                    ?.let { BackupKey.derive(it, salt, logN) }
                    .also { derived = it }
            }
        }
    val keep = { if (kept == null) derived?.let { key -> passphrase?.let { adopt(it, key) } } }
    return when (opened) {
        is BackupCipher.Opened.Open -> Plain.Open(opened.stream, keep)
        BackupCipher.Opened.Locked -> Plain.Shut(Refused.Locked)
        BackupCipher.Opened.WrongPassphrase -> Plain.Shut(Refused.WrongPassphrase)
        BackupCipher.Opened.Damaged -> Plain.Shut(Refused.Invalid(BackupRefusal.Damaged))
    }
}
