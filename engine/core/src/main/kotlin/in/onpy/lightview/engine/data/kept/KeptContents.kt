// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.data.kept

import `in`.onpy.lightview.engine.data.db.IN_CHUNK
import `in`.onpy.lightview.engine.data.db.TableChanges
import `in`.onpy.lightview.engine.data.db.writing
import `in`.onpy.lightview.engine.data.identity.Fingerprint
import `in`.onpy.lightview.engine.kept.db.KeptDatabase
import `in`.onpy.lightview.engine.kept.db.Master
import `in`.onpy.lightview.engine.kept.db.Tag_dump

/** Kept content in and out, for backup and sync. Shares the store's database, so [changes] counts its writes too. */
class KeptContents internal constructor(private val database: KeptDatabase) {
    private val q = database.keptQueries

    val changes = TableChanges(q.contents(), q.madeMasterIds())

    fun all(): List<Pair<String, Fingerprint>> =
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

    /** Of [fingerprints], those kept, with their IDs. */
    fun idsFor(fingerprints: Collection<Fingerprint>): Map<Fingerprint, String> =
        fingerprints.map { it.hex }.chunked(IN_CHUNK).flatMap { q.contentsFor(it).executeAsList() }.associate {
            Fingerprint(it.fingerprint) to it.content_id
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
                // The first ID recorded wins.
                q.registerContent(c.key, c.fingerprint.hex)
                q.markRestored(c.key, now)
            }
        }
}

data class BackupBytes(val details: Long, val previews: Long)
