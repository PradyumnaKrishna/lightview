// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.store

import app.cash.sqldelight.Query
import `in`.onpy.lightview.engine.catalog.IN_CHUNK
import `in`.onpy.lightview.engine.io.BlockFile
import `in`.onpy.lightview.engine.io.writing
import `in`.onpy.lightview.engine.kept.db.KeptDatabase
import `in`.onpy.lightview.engine.kept.db.Master
import `in`.onpy.lightview.engine.kept.db.Tag_dump
import `in`.onpy.lightview.engine.user.Fingerprint
import java.io.File

/**
 * What cost bandwidth; never rebuilt. Kept data is keyed by the file as first kept
 * (`locator|size|modified_at`). The same content found under another key (moved, or listed
 * through another backend) is matched by fingerprint and reuses it instead of downloading again.
 */
class KeptStore(private val database: KeptDatabase) {
    private val q = database.keptQueries

    val changes = TableChanges(q.contents(), q.madeMasterIds())

    fun dump(key: String): Tag_dump? = q.dumpFor(key).executeAsOneOrNull()

    fun blocks(key: String, first: Long = 0, last: Long = Long.MAX_VALUE): Map<Long, ByteArray> =
        q.blocksBetween(key, first, last).executeAsList().associateTo(sortedMapOf()) { it.block_index to it.data_ }

    fun firstBlock(key: String, size: Long): ByteArray? = if (size == 0L) ByteArray(0) else blocks(key, 0, 0)[0]

    /** @return the key the content's kept data lives under, which may be another than [key]. */
    fun putRead(
        key: String,
        fingerprint: Fingerprint,
        fetched: Map<Long, ByteArray>,
        extractor: Long,
        tags: ByteArray,
        error: String?,
    ): String =
        database.writing {
            val id = idFor(fingerprint) ?: key
            fetched.forEach { (index, data) -> q.putBlock(id, index, data) }
            q.putDump(id, extractor, tags, fetched.values.sumOf { it.size.toLong() }, error)
            register(id, fingerprint)
            id
        }

    fun master(key: String): Master? = q.masterFor(key).executeAsOneOrNull()

    fun putMaster(master: Master) = q.putMaster(master)

    /** A kept master is never dropped here: it cost a download and nothing replaces it. */
    fun forgetFailures(keys: Collection<String>) = q.forgetMasters(keys)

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

    /** On the user's word only. Rows go first, so a crash leaves only files no row names. */
    fun forget(keys: Collection<String>, masterFile: (String) -> File) {
        keys.chunked(IN_CHUNK).forEach { q.forgetContent(it) }
        keys.forEach { masterFile(it).delete() }
    }

    /** On the user's word only. */
    fun forgetMasters(keys: Collection<String>, masterFile: (String) -> File) {
        keys.chunked(IN_CHUNK).forEach { q.forgetMastersOf(it) }
        keys.forEach { masterFile(it).delete() }
    }

    /** On the user's word only: archived long enough. */
    fun forgetArchived(keys: Collection<String>, masterFile: (String) -> File) {
        keys.chunked(IN_CHUNK).forEach { q.forgetArchived(it) }
        keys.forEach { masterFile(it).delete() }
    }

    fun idFor(fingerprint: Fingerprint): String? = q.contentFor(fingerprint.hex).executeAsOneOrNull()

    // The first ID recorded wins.
    private fun register(id: String, fingerprint: Fingerprint) = q.registerContent(id, fingerprint.hex)

    fun contents(): List<Pair<String, Fingerprint>> =
        q.contents().executeAsList().map { it.content_id to Fingerprint(it.fingerprint) }

    fun backupBytes(): BackupBytes = q.backupBytes().executeAsOne().let { BackupBytes(it.details, it.previews) }

    fun madeMasters(ids: Collection<String>): Int =
        ids.chunked(IN_CHUNK).sumOf { q.madeMastersAmong(it).executeAsOne() }.toInt()

    fun madeMasterIds(): Set<String> = q.madeMasterIds().executeAsList().toSet()

    class Kept(val blocks: Map<Long, ByteArray>, val dump: Tag_dump?, val master: Master?)

    /** One query per kind rather than three per content: a backup reads a few dozen at a time. */
    fun keptOf(ids: Collection<String>): Map<String, Kept> {
        val blocks = q.blocksOf(ids).executeAsList().groupBy({ it.content_key }, { it.block_index to it.data_ })
        val dumps = q.dumpsOf(ids).executeAsList().associateBy { it.content_key }
        val masters = q.mastersOf(ids).executeAsList().associateBy { it.content_key }
        return ids.associateWith { id ->
            Kept(blocks[id].orEmpty().toMap(sortedMapOf()), dumps[id], masters[id])
        }
    }

    class Restored(
        val key: String,
        val fingerprint: Fingerprint,
        val blocks: Map<Long, ByteArray>,
        val dump: Dump?,
        val master: Master?,
    )

    class Dump(val extractor: Long, val tags: ByteArray, val error: String?)

    /** Pass only contents not kept already, and write each master's file first. */
    fun restore(contents: List<Restored>, now: Long) =
        database.writing {
            for (c in contents) {
                c.blocks.forEach { (index, data) -> q.putBlockIfAbsent(c.key, index, data) }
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

    companion object {
        const val BLOCK = BlockFile.BLOCK
    }
}

data class BackupBytes(val details: Long, val previews: Long)

data class KeptUsage(val bytes: Long, val cost: Long)
