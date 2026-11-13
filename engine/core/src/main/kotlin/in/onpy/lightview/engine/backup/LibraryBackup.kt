// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.io.readBytesUpTo
import `in`.onpy.lightview.engine.kept.db.Master
import `in`.onpy.lightview.engine.preview.PreviewFiles
import `in`.onpy.lightview.engine.preview.PreviewProcessor
import `in`.onpy.lightview.engine.store.KeptStore
import `in`.onpy.lightview.engine.store.TableChanges
import `in`.onpy.lightview.engine.user.ChoiceLogFile
import `in`.onpy.lightview.engine.user.Fingerprint
import `in`.onpy.lightview.engine.user.UserData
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

/**
 * Backs up the library on this phone in the backup format and
 * restores such backups by merging them in.
 *
 * A backup holds the user's choices and, by level, each content's kept data keyed by
 * fingerprint; never the catalog, which listing the folders rebuilds. A restore merges:
 * the choices into the log, and each content's data, unless this phone already keeps
 * that content, under the key of the file the record names. A file listed at the same
 * place then finds it with no read at all; a moved file finds it by fingerprint after
 * its first-block read (MetadataProcessor). Restored data no listed file takes is
 * dropped once the library has been walked in full ([dropUnmatched]).
 *
 * Items, the copies devices keep in Drive's app data (§10.5), carry the same content
 * records and merge the same way ([items], [mergeItems]).
 *
 * None of this touches the cloud: the caller supplies the streams and moves the packs.
 */
class LibraryBackup(
    private val catalog: CatalogDatabase,
    private val kept: KeptStore,
    private val user: UserData,
    private val previews: PreviewFiles,
    private val clock: Clock,
) {
    fun sizes(): Map<BackupLevel, Long> {
        val choices = user.log().size.toLong() * OP_BYTES
        val totals = kept.backupBytes()
        val thumbnails =
            masterThumbnails().entries.sumOf { (key, version) ->
                previews.thumbnail(key, TIER, version).length()
            }
        return mapOf(
            BackupLevel.Data to choices,
            BackupLevel.Details to choices + totals.details + thumbnails,
            BackupLevel.Complete to choices + totals.details + totals.previews,
        )
    }

    /**
     * A preview or thumbnail whose file disappears halfway is left out, so the manifest's counts
     * may be a little high. A file not [encrypted] leaves out folders' crypt checks: anyone who
     * finds it could test rclone passwords against one offline. Leaves [out] open.
     */
    fun write(
        out: OutputStream,
        level: BackupLevel,
        appVersion: String,
        device: String,
        encrypted: Boolean,
        progress: (done: Int, total: Int) -> Unit,
    ): BackupManifest {
        val ops = user.log(cryptChecks = encrypted)
        val contents = if (level == BackupLevel.Data) emptyList() else kept.contents()
        val plan = plan(level)
        val ids = contents.map { it.first }.toSet()
        val manifest =
            BackupManifest.new(
                createdAt = clock.instant(),
                appVersion = appVersion,
                device = device,
                level = level,
                folders = folders(),
                counts =
                    BackupCounts(
                        ops = ops.size,
                        contents = contents.size,
                        thumbnails = plan.thumbnails.keys.count { it in ids },
                        previews = if (level == BackupLevel.Complete) kept.madeMasters(ids) else 0,
                    ),
                bytes = sizes().getValue(level),
            )
        val zip = ZipOutputStream(out.buffered(BUFFER))
        zip.deflated(MANIFEST, manifest.encode().toByteArray())
        zip.deflated(CHOICES, ChoiceLogFile.encode(ops).toByteArray())
        progress(0, contents.size)
        var written = 0
        for (chunk in contents.chunked(READ_BATCH)) {
            val data = kept.keptOf(chunk.map { it.first })
            for ((id, fingerprint) in chunk) {
                writeContent(zip, id, fingerprint, data.getValue(id), plan)
                progress(++written, contents.size)
            }
        }
        zip.finish()
        zip.flush()
        return manifest
    }

    private fun plan(level: BackupLevel) =
        Plan(
            level = level,
            files = if (level == BackupLevel.Data) emptyMap() else listedFiles(),
            ignored =
                catalog.backupQueries.ignoredProblems().executeAsList().groupBy(
                    { it.content_key },
                    { it.stage },
                ),
            // Rebuilt from the preview when the backup has one, so carried only without it.
            thumbnails = if (level == BackupLevel.Details) masterThumbnails() else emptyMap(),
        )

    internal class Plan(
        val level: BackupLevel,
        val files: Map<String, ContentRecord.File>,
        val ignored: Map<String, List<String>>,
        val thumbnails: Map<String, Long>,
    )

    private fun writeContent(
        zip: ZipOutputStream,
        id: String,
        fingerprint: Fingerprint,
        data: KeptStore.Kept,
        plan: Plan,
    ): Boolean {
        val blocks = data.blocks
        val dump = data.dump
        val master = data.master
        val previewFile =
            master?.takeIf { it.failure == null && plan.level == BackupLevel.Complete }?.let {
                readOrNull(
                    previews.master(id),
                )
            }
        val thumbnail =
            plan.thumbnails[id]?.let { version ->
                readOrNull(previews.thumbnail(id, TIER, version))?.let {
                    version to
                        it
                }
            }
        val record =
            ContentRecord(
                fingerprint = fingerprint,
                size = sizeOf(id),
                file = plan.files[id],
                blocks = blocks.keys.toList(),
                tags = dump?.let { ContentRecord.Tags(it.extractor_version, it.error) },
                thumbnail = thumbnail?.let { ContentRecord.Thumbnail(TIER, it.first) },
                // A failure is carried at every level, so a restore does not download the original only to fail again.
                preview =
                    master?.takeIf { it.failure != null || previewFile != null }?.let {
                        ContentRecord.Preview(it.master_version, it.decoder_version, it.width, it.height, it.failure)
                    },
                ignored = plan.ignored[id].orEmpty().toSet(),
            )
        val dir = "$CONTENT${fingerprint.hex}/"
        zip.deflated("$dir$RECORD", record.encode().toByteArray())
        if (blocks.isNotEmpty()) {
            zip.putNextEntry(ZipEntry("$dir$HEADER"))
            blocks.values.forEach(zip::write)
            zip.closeEntry()
        }
        dump?.let { zip.stored("$dir$TAGS", it.tags) }
        thumbnail?.let { zip.stored("$dir$THUMBNAIL", it.second) }
        previewFile?.let { zip.stored("$dir$PREVIEW", it) }
        return previewFile != null
    }

    /** What [inspect] found at the start of a file. */
    sealed interface Inspected {
        data class Backup(val manifest: BackupManifest) : Inspected

        /** Not a backup this app can restore; [reason] says why, for the user. */
        data class Invalid(val reason: String) : Inspected
    }

    /** The result of a [restore]. */
    sealed interface Restored {
        data class Merged(
            val manifest: BackupManifest,
            val choices: UserData.MergeReport,
            val contents: Int,
            val skipped: Int,
        ) : Restored

        /** Not a backup this app can restore; nothing changed. */
        data class Invalid(val reason: String) : Restored
    }

    fun inspect(input: InputStream): Inspected =
        try {
            when (val decoded = readManifest(ZipInputStream(BufferedInputStream(input)))) {
                is BackupManifest.Decoded.Valid -> Inspected.Backup(decoded.manifest)
                is BackupManifest.Decoded.Invalid -> Inspected.Invalid(decoded.reason)
            }
        } catch (e: ZipException) {
            Inspected.Invalid("The file is damaged: ${e.message}")
        }

    /** Each batch is one transaction, so a restore stopped part-way keeps what it merged and a rerun finishes it. */
    fun restore(input: InputStream): Restored {
        val zip = ZipInputStream(BufferedInputStream(input, BUFFER))
        try {
            val manifest =
                when (val decoded = readManifest(zip)) {
                    is BackupManifest.Decoded.Invalid -> return Restored.Invalid(decoded.reason)
                    is BackupManifest.Decoded.Valid -> decoded.manifest
                }
            if (zip.nextEntry?.name !=
                CHOICES
            ) {
                return Restored.Invalid("The backup is incomplete: its choices are missing")
            }
            val choices =
                when (val decoded = ChoiceLogFile.decode(zip.readBytes().decodeToString())) {
                    is ChoiceLogFile.Decoded.Invalid -> {
                        return Restored.Invalid(decoded.reason)
                    }

                    is ChoiceLogFile.Decoded.Valid -> {
                        user.mergeLog(decoded.ops).let {
                            it.copy(
                                skipped =
                                    it.skipped + decoded.skipped,
                            )
                        }
                    }
                }
            val merged = mergeContents(listOf(zip).iterator(), withPreviews = true)
            return Restored.Merged(manifest, choices, merged.restored, merged.skipped)
        } catch (e: ZipException) {
            return Restored.Invalid("The file is damaged: ${e.message}")
        }
    }

    private class MergedContents(val restored: Int, val skipped: Int)

    private fun mergeContents(zips: Iterator<ZipInputStream>, withPreviews: Boolean): MergedContents {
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
                    HEADER -> {
                        content.header = zip.readBytes().also { batchBytes += it.size }
                    }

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

    fun items(): Items = Items()

    /** See [items]. */
    inner class Items internal constructor() {
        // Thumbnails made from a preview always go with the details: a device that takes no
        // previews could not make them.
        private val plan = plan(BackupLevel.Details).let { Plan(it.level, it.files, it.ignored, masterThumbnails()) }

        val sources: List<ItemSource> =
            run {
                val taken = listedContents()
                val made = kept.madeMasterIds()
                kept.contents().map { (key, fingerprint) ->
                    ItemSource(
                        key,
                        fingerprint,
                        monthOf(taken[key]),
                        plan.files[key]?.let { "${it.id}|${sizeOf(key)}|${it.modifiedAt}" },
                        key in made,
                    )
                }
            }

        /**
         * [source]'s details item: its record, header blocks, tag dump and, when it was made
         * from a preview, its thumbnail, as a ZIP in the backup's content layout (§4).
         */
        fun details(source: ItemSource): ByteArray {
            val data = kept.keptOf(listOf(source.key)).getValue(source.key)
            return zipOf { writeContent(it, source.key, source.fingerprint, data, plan) }
        }

        /** Null when the preview file is gone. */
        fun preview(source: ItemSource): ByteArray? {
            val master = kept.master(source.key)?.takeIf { it.failure == null } ?: return null
            val bytes = readOrNull(previews.master(source.key)) ?: return null
            val record =
                ContentRecord(
                    fingerprint = source.fingerprint,
                    size = sizeOf(source.key),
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

    /** Items that aren't readable ZIPs change nothing. */
    fun mergeItems(items: List<ByteArray>): Int =
        try {
            mergeContents(items.map { ZipInputStream(it.inputStream()) }.iterator(), withPreviews = true).restored
        } catch (_: ZipException) {
            0
        } catch (_: EOFException) {
            0
        }

    class Holdings(val kept: Map<String, Fingerprint>, val previews: Set<String>)

    fun holdings(): Holdings = Holdings(kept.contents().toMap(), kept.madeMasterIds())

    private val listedChanges = TableChanges(catalog.backupQueries.listedContents())

    fun changes(): Long = kept.changes.count + listedChanges.count

    /** Taken times are epoch millis of the wall clock read as UTC. */
    fun listedContents(): Map<String, Long?> =
        catalog.backupQueries
            .listedContents()
            .executeAsList()
            .associate { it.content_key to it.taken }

    private fun zipOf(write: (ZipOutputStream) -> Unit): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use(write)
        return out.toByteArray()
    }

    private class Content(val record: ContentRecord) {
        var header: ByteArray? = null
        var tags: ByteArray? = null
        var thumbnail: ByteArray? = null
        var preview: ByteArray? = null
    }

    /** Files first, then rows, so a row always names a complete file. */
    private fun merge(batch: List<Content>): Int {
        if (batch.isEmpty()) return 0
        val now = clock.millis()
        val keptAs = batch.associateWith { kept.idFor(it.record.fingerprint) }
        // A preview item alone (no header, no tags) only adds to content kept already.
        val keyed =
            batch
                .filter { keptAs[it] == null && (it.record.blocks.isNotEmpty() || it.record.tags != null) }
                .map { keyFor(it.record) to it }
        for ((key, content) in keyed) {
            content.preview?.let { previews.write(previews.master(key), it) }
            content.thumbnail?.let { bytes ->
                content.record.thumbnail?.let { previews.write(previews.thumbnail(key, it.tier, it.version), bytes) }
            }
        }
        kept.restore(keyed.map { (key, content) -> restoredData(key, content) }, now)
        // A preview for content kept already without a made one (a pack sent once it was made).
        val previewed = mutableListOf<String>()
        for ((content, key) in keptAs) {
            val preview = content.preview ?: continue
            if (key == null || kept.master(key)?.let { it.failure == null } == true) continue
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
            previewed.forEach { catalog.previewQueries.setMaster(it, PreviewProcessor.MASTER_KEPT) }
            // The user's word on a problem holds for content this phone kept already, too.
            for (content in batch) {
                content.record.ignored.forEach { catalog.backupQueries.restoreIgnored(it, keys.getValue(content)) }
            }
        }
        return keyed.size
    }

    private fun restoredData(key: String, content: Content): KeptStore.Restored {
        val record = content.record
        val header = content.header ?: ByteArray(0)
        // Each block is BLOCK bytes, but the file's last; the record lists them in order.
        val blocks =
            record.blocks
                .withIndex()
                .associate { (i, index) ->
                    val start = i * KeptStore.BLOCK
                    index to header.copyOfRange(minOf(start, header.size), minOf(start + KeptStore.BLOCK, header.size))
                }.filterValues { it.isNotEmpty() }
        return KeptStore.Restored(
            key = key,
            fingerprint = record.fingerprint,
            blocks = blocks,
            dump = record.tags?.let { tags -> content.tags?.let { KeptStore.Dump(tags.extractor, it, tags.error) } },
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

    /**
     * Drops restored data that no listed file took, with its preview files, once every
     * folder has been walked in full since the restore and every listed file has had its
     * header read: nothing else could take it. Files in skipped folders are read no
     * further, so restored data of the same size as one of them that was never read is
     * kept: it may be that file, moved there. The user's choices stay (they attach if
     * the file appears later). Data a file took is kept as any other.
     *
     * @return contents dropped.
     */
    fun dropUnmatched(): Int {
        val since = kept.restoredSince() ?: return 0
        if (!catalog.backupQueries.settledSince(since).executeAsOne()) return 0
        val restored = kept.restoredIds()
        val used = restored.chunked(CHUNK).flatMap { catalog.backupQueries.keysInUse(it).executeAsList() }.toSet()
        val skippedSizes =
            catalog.backupQueries
                .unreadSkippedSizes()
                .executeAsList()
                .toSet()
        val unmatched = restored.filter { it !in used && sizeOf(it) !in skippedSizes }
        val states = unmatched.chunked(CHUNK).flatMap { catalog.previewQueries.thumbnailsOf(it).executeAsList() }
        catalog.transaction {
            unmatched.chunked(CHUNK).forEach {
                catalog.previewQueries.forgetPreviewState(it)
                catalog.backupQueries.forgetIgnored(it)
            }
        }
        kept.forget(unmatched, previews::master)
        states.forEach { s ->
            s.thumb_version?.let { v -> s.thumb_tier?.let { previews.thumbnail(s.content_key, it, v).delete() } }
        }
        kept.settleRestored(used)
        return unmatched.size
    }

    /** Must match the `asset_content` view's key rule, so a file at the same place finds its data with no read. */
    private fun keyFor(record: ContentRecord): String =
        record.file?.let { "${it.id}|${record.size}|${it.modifiedAt}" }
            ?: "restored|${record.size}|${record.fingerprint.hex}"

    private fun listedFiles(): Map<String, ContentRecord.File> =
        catalog.backupQueries.listedFiles().executeAsList().associate {
            it.content_key to ContentRecord.File(sourceOf(it.kind), it.locator, it.name, it.parent_path, it.modified_at)
        }

    /** The library's folders, as a backup names them. */
    fun folders(): List<BackupFolder> =
        catalog.librarySourceQueries.all().executeAsList().map {
            BackupFolder(
                source = sourceOf(it.kind),
                crypt = it.kind == CRYPT_KIND,
                id = it.root,
                name = it.display_name,
            )
        }

    /** The versions of thumbnails rendered from a master, by content key. */
    private fun masterThumbnails(): Map<String, Long> =
        catalog.backupQueries
            .masterThumbnails()
            .executeAsList()
            .associate { it.content_key to it.thumb_version!! }

    private companion object {
        const val MANIFEST = "manifest.json"
        const val CHOICES = "choices.json"
        const val CONTENT = "content/"
        const val RECORD = "record.json"
        const val HEADER = "header.bin"
        const val TAGS = "tags.gz"
        const val THUMBNAIL = "thumbnail.webp"
        const val PREVIEW = "preview.webp"
        const val TIER = PreviewProcessor.TIER_MASTER
        const val CRYPT_KIND = "drive-crypt"
        const val BUFFER = 64 * 1024
        const val BATCH = 200

        /** What a merge batch holds in memory at most, about: a few preview-sized contents past it. */
        const val BATCH_BYTES = 16L shl 20

        const val READ_BATCH = 64
        const val CHUNK = 500

        const val OP_BYTES = 200L

        const val MAX_MANIFEST_BYTES = 64 * 1024

        /** Every backend is Drive today; the catalog's kinds add only whether crypt is in between. */
        fun sourceOf(kind: String) = "drive"

        fun readManifest(zip: ZipInputStream): BackupManifest.Decoded {
            if (zip.nextEntry?.name != MANIFEST) return BackupManifest.Decoded.Invalid("Not a Light View backup")
            val bytes = zip.readBytesUpTo(MAX_MANIFEST_BYTES + 1)
            if (bytes.size > MAX_MANIFEST_BYTES) return BackupManifest.Decoded.Invalid("Not a Light View backup")
            return BackupManifest.decode(bytes.decodeToString())
        }

        fun ZipOutputStream.deflated(name: String, bytes: ByteArray) {
            putNextEntry(ZipEntry(name))
            write(bytes)
            closeEntry()
        }

        /** Already compressed (WebP, gzip): stored, which needs the CRC up front. */
        fun ZipOutputStream.stored(name: String, bytes: ByteArray) {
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

        fun monthOf(taken: Long?): String =
            taken?.let {
                java.time.Instant
                    .ofEpochMilli(it)
                    .toString()
                    .take(MONTH_CHARS)
            } ?: "unknown"

        const val MONTH_CHARS = 7

        fun readOrNull(file: File): ByteArray? =
            try {
                file.readBytes()
            } catch (_: FileNotFoundException) {
                null
            }

        /** Keys are `locator|size|modified` or `restored|size|fingerprint`; the locator may contain `|`. */
        fun sizeOf(id: String): Long =
            if (id.startsWith("restored|")) {
                id.split('|')[1].toLong()
            } else {
                id.substringBeforeLast('|').substringAfterLast('|').toLong()
            }
    }
}
