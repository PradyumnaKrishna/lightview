// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.store

import app.cash.sqldelight.Query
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

    /** A restore without previews: rows naming master files go with the files; failures stay. */
    fun forgetMasterFiles() = q.forgetMasterFiles()

    fun masterAverage(): Double? = q.masterAverage().executeAsOne().avg

    fun masterBytes(): Query<Long> = q.masterBytes()

    fun usage(keys: Collection<String>): KeptUsage =
        keys.chunked(CHUNK).fold(KeptUsage(0, 0)) { total, chunk ->
            val row = q.keptBytes(chunk).executeAsOne()
            KeptUsage(total.bytes + row.bytes, total.cost + row.cost)
        }

    fun masterUsage(keys: Collection<String>): KeptUsage =
        keys.chunked(CHUNK).fold(KeptUsage(0, 0)) { total, chunk ->
            val row = q.masterBytesOf(chunk).executeAsOne()
            KeptUsage(total.bytes + row.bytes, total.cost + row.cost)
        }

    /** On the user's word only. Rows go first, so a crash leaves only files no row names. */
    fun forget(keys: Collection<String>, masterFile: (String) -> File) {
        keys.chunked(CHUNK).forEach { q.forgetContent(it) }
        keys.forEach { masterFile(it).delete() }
    }

    /** On the user's word only. */
    fun forgetMasters(keys: Collection<String>, masterFile: (String) -> File) {
        keys.chunked(CHUNK).forEach { q.forgetMastersOf(it) }
        keys.forEach { masterFile(it).delete() }
    }

    fun idFor(fingerprint: Fingerprint): String? = q.contentFor(fingerprint.hex).executeAsOneOrNull()

    // The first ID recorded wins.
    private fun register(id: String, fingerprint: Fingerprint) = q.registerContent(id, fingerprint.hex)

    /**
     * Maps tag dumps kept before this mapping existed, from their kept block 0: local
     * work only, idempotent. A dump whose block 0 is not kept is left unmapped; it is
     * still found under its own key.
     *
     * @return dumps mapped.
     *
     * Deprecated: maps kept.db from before content IDs, for moving from
     * the app's earlier versions and pre-squash installs.
     */
    fun backfill(): Int {
        var mapped = 0
        // Committed in chunks: one transaction per row would cost a sync each.
        for (chunk in q.unregistered().executeAsList().chunked(CHUNK)) {
            database.transaction {
                for (id in chunk) {
                    val size = sizeOf(id) ?: continue
                    val first = firstBlock(id, size)
                    if (first == null || first.size.toLong() != minOf(size, BlockFile.BLOCK.toLong())) continue
                    register(id, Fingerprint.of(size, first))
                    mapped++
                }
            }
        }
        return mapped
    }

    private companion object {
        const val CHUNK = 500
    }

    /** The size within a `locator|size|modified_at` key; the locator may itself contain `|`. */
    private fun sizeOf(id: String): Long? = id.substringBeforeLast('|', "").substringAfterLast('|').toLongOrNull()
}

data class KeptUsage(val bytes: Long, val cost: Long)
