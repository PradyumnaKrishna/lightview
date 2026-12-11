// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.store

import app.cash.sqldelight.Query
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import `in`.onpy.lightview.engine.catalog.IN_CHUNK
import `in`.onpy.lightview.engine.io.CRYPT_BLOCK_SIZE
import `in`.onpy.lightview.engine.io.writing
import `in`.onpy.lightview.engine.kept.db.KeptDatabase
import `in`.onpy.lightview.engine.kept.db.Master
import `in`.onpy.lightview.engine.kept.db.Tag_dump
import `in`.onpy.lightview.engine.metadata.RawTags
import `in`.onpy.lightview.engine.preview.EmbeddedPreview
import `in`.onpy.lightview.engine.user.Fingerprint
import java.io.File

/**
 * What cost bandwidth; never rebuilt. Kept data is keyed by the file as first kept
 * (`locator|size|modified_at`). The same content found under another key (moved, or listed
 * through another backend) is matched by fingerprint and reuses it instead of downloading again.
 */
class KeptStore(private val driver: SqlDriver) {
    private val database = KeptDatabase(driver)
    private val q = database.keptQueries

    val changes = TableChanges(q.contents(), q.madeMasterIds())

    fun dump(key: String): Tag_dump? = q.dumpFor(key).executeAsOneOrNull()

    fun fingerprint(key: String): Fingerprint? = q.fingerprintOf(key).executeAsOneOrNull()?.let(::Fingerprint)

    /**
     * @param embedded the thumbnail the original embeds, kept for its tile until a preview is made.
     * @return the key the content's kept data lives under, which may be another than [key].
     */
    fun putRead(
        key: String,
        fingerprint: Fingerprint,
        bytesRead: Long,
        extractor: Long,
        tags: ByteArray,
        error: String?,
        embedded: ByteArray? = null,
    ): String =
        database.writing {
            val id = idFor(fingerprint) ?: key
            q.putDump(id, extractor, tags, bytesRead, error)
            val master = q.masterFor(id).executeAsOneOrNull()
            if (embedded != null && (master == null || master.failure != null)) q.putEmbedded(id, embedded)
            register(id, fingerprint)
            id
        }

    fun embedded(key: String): ByteArray? = q.embeddedFor(key).executeAsOneOrNull()

    fun master(key: String): Master? = q.masterFor(key).executeAsOneOrNull()

    fun masters(keys: Collection<String>): Map<String, Master> =
        keys.chunked(IN_CHUNK).flatMap { q.mastersOf(it).executeAsList() }.associateBy { it.content_key }

    /** A made master takes over the tile, so the embedded thumbnail goes. */
    fun putMaster(master: Master) =
        database.writing {
            q.putMaster(master)
            if (master.failure == null) q.forgetEmbedded(master.content_key)
        }

    /** A kept master is never dropped here: it cost a download and nothing replaces it. */
    fun forgetFailures(keys: Collection<String>) = q.forgetFailures(keys)

    fun outdatedFailures(decoder: Long): List<String> = q.outdatedFailures(decoder).executeAsList()

    fun masterAverage(): Double? = q.masterAverage().executeAsOne().avg

    fun masterBytes(): Query<Long> = q.masterBytes()

    fun usage(keys: Collection<String>): KeptUsage =
        keys.chunked(IN_CHUNK).fold(KeptUsage(0, 0)) { total, chunk ->
            val row = q.keptBytes(chunk).executeAsOne()
            KeptUsage(total.bytes + row.bytes, total.cost + row.cost)
        }

    fun masterUsage(keys: Collection<String>): KeptUsage =
        keys.chunked(IN_CHUNK).fold(KeptUsage(0, 0)) { total, chunk ->
            val row = q.masterBytesOf(chunk).executeAsOne()
            KeptUsage(total.bytes + row.bytes, total.cost + row.cost)
        }

    /** Once no present file holds the content. Rows go first, so a crash leaves only files no row names. */
    fun forget(keys: Collection<String>, masterFile: (String) -> File) {
        keys.chunked(IN_CHUNK).forEach { q.forgetContent(it) }
        keys.forEach { masterFile(it).delete() }
    }

    /** On the user's word only. */
    fun forgetMadeMasters(keys: Collection<String>, masterFile: (String) -> File) {
        keys.chunked(IN_CHUNK).forEach { q.forgetMadeMasters(it) }
        keys.forEach { masterFile(it).delete() }
    }

    /** Of content archived long enough; [keys] may name content already forgotten. */
    fun forgetArchived(keys: Collection<String>, masterFile: (String) -> File) {
        val left = keys.chunked(IN_CHUNK).flatMap { q.archivedLeft(it).executeAsList() }
        left.chunked(IN_CHUNK).forEach { q.forgetArchived(it) }
        left.forEach { masterFile(it).delete() }
    }

    fun idFor(fingerprint: Fingerprint): String? = q.contentFor(fingerprint.hex).executeAsOneOrNull()

    /** Of [fingerprints], those kept, with their IDs. */
    fun idsFor(fingerprints: Collection<Fingerprint>): Map<Fingerprint, String> =
        fingerprints.map { it.hex }.chunked(IN_CHUNK).flatMap { q.contentsFor(it).executeAsList() }.associate {
            Fingerprint(it.fingerprint) to it.content_id
        }

    // The first ID recorded wins.
    private fun register(id: String, fingerprint: Fingerprint) = q.registerContent(id, fingerprint.hex)

    fun contents(): List<Pair<String, Fingerprint>> =
        q.contents().executeAsList().map { it.content_id to Fingerprint(it.fingerprint) }

    fun backupBytes(): BackupBytes = q.backupBytes().executeAsOne().let { BackupBytes(it.details, it.previews) }

    fun madeMasterIds(): Set<String> = q.madeMasterIds().executeAsList().toSet()

    class Kept(val dump: Tag_dump?, val master: Master?)

    /** One query per kind rather than two per content: a backup reads a few dozen at a time. */
    fun keptOf(ids: Collection<String>): Map<String, Kept> {
        val dumps = q.dumpsOf(ids).executeAsList().associateBy { it.content_key }
        val masters = q.mastersOf(ids).executeAsList().associateBy { it.content_key }
        return ids.associateWith { id -> Kept(dumps[id], masters[id]) }
    }

    class Restored(val key: String, val fingerprint: Fingerprint, val dump: Dump?, val master: Master?)

    class Dump(val extractor: Long, val tags: ByteArray, val error: String?)

    /** Pass only contents not kept already, and write each master's file first. */
    fun restore(contents: List<Restored>, now: Long) =
        database.writing {
            for (c in contents) {
                // Read nothing for it on this phone: the backup's cost was paid where it was made.
                c.dump?.let { q.putDump(c.key, it.extractor, it.tags, 0, it.error) }
                c.master?.let { q.putMaster(it) }
                register(c.key, c.fingerprint)
                q.markRestored(c.key, now)
            }
        }

    fun restoredSince(): Long? = q.restoredSince().executeAsOne().since

    fun restoredIds(): List<String> = q.restoredIds().executeAsList()

    fun settleRestored(ids: Collection<String>) = ids.chunked(IN_CHUNK).forEach { q.forgetRestored(it) }

    /** While header blocks are left, or most of the file is space removed data left. */
    fun wantsCompacting(): Boolean = q.anyBlocks().executeAsOne() || mostlyFree()

    private fun mostlyFree(): Boolean {
        val free = pragma("freelist_count")
        return free * 2 > pragma("page_count") && free * pragma("page_size") >= COMPACT_FROM_BYTES
    }

    /**
     * Empties the header blocks a batch at a time, then rewrites what is left. Freeing a gigabyte
     * reads all of it, and Android's SQLite would also overwrite it with zeros, so this never runs
     * on the way to start, and frees only where overwriting costs nothing more. A content's
     * embedded thumbnail is taken out of its blocks before the first of them goes.
     *
     * @return false when [keepGoing] stopped it first.
     */
    fun compact(keepGoing: () -> Boolean = { true }): Boolean {
        while (q.anyBlocks().executeAsOne()) {
            if (!keepGoing()) return false
            database.writing {
                pragma("secure_delete = FAST")
                val batch = q.someBlocks().executeAsList()
                q.dumpsWantingEmbedded(batch.map { it.content_key }.distinct()).executeAsList().forEach {
                    embeddedFromBlocks(it.content_key, it.tags)?.let { bytes -> q.putEmbedded(it.content_key, bytes) }
                }
                q.forgetBlocks(batch.map { it.row })
            }
        }
        if (mostlyFree()) driver.execute(null, "VACUUM", 0)
        return true
    }

    private fun embeddedFromBlocks(key: String, tags: ByteArray): ByteArray? {
        val preview = EmbeddedPreview.locate(RawTags.decode(tags)) ?: return null
        val first = preview.offset / CRYPT_BLOCK_SIZE
        val last = (preview.offset + preview.length - 1) / CRYPT_BLOCK_SIZE
        val blocks = q.blocksBetween(key, first, last).executeAsList()
        if (blocks.size.toLong() != last - first + 1) return null
        val bytes = ByteArray(preview.length)
        var written = 0
        for (block in blocks) {
            val from = maxOf(preview.offset - block.block_index * CRYPT_BLOCK_SIZE, 0).toInt()
            val n = minOf(block.data_.size - from, preview.length - written)
            if (n <= 0) return null
            System.arraycopy(block.data_, from, bytes, written, n)
            written += n
        }
        return bytes.takeIf { written == preview.length }
    }

    // A query, as Android runs a statement that returns a row only as one.
    private fun pragma(statement: String): Long =
        driver
            .executeQuery(
                null,
                "PRAGMA $statement",
                { QueryResult.Value(if (it.next().value) it.getLong(0) else null) },
                0,
            ).value ?: 0

    private companion object {
        const val COMPACT_FROM_BYTES = 8L shl 20
    }
}

data class BackupBytes(val details: Long, val previews: Long)

data class KeptUsage(val bytes: Long, val cost: Long)
