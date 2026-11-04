// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.kept

import `in`.onpy.lightview.engine.io.BlockFile
import `in`.onpy.lightview.engine.kept.db.KeptDatabase
import `in`.onpy.lightview.engine.user.Fingerprint

/**
 * Which key each content's kept data (header blocks, tag dump, master) lives under,
 * found by the content's [Fingerprint].
 *
 * Kept data is keyed by the file as first kept (`locator|size|modified_at`), and that
 * key stays the content's ID. The same content found again under another key (moved
 * while the catalog was rebuilt, or listed through another backend, whose locators
 * differ) is matched by fingerprint after its header read, and reuses the kept data,
 * its master above all, instead of downloading it again.
 *
 * The owner of the `content` table in `kept.db`, which is never rebuilt.
 */
class KeptContent(private val kept: KeptDatabase) {
    /** The ID kept data for [fingerprint] lives under, or null when none is kept. */
    fun idFor(fingerprint: Fingerprint): String? = kept.keptQueries.contentFor(fingerprint.hex).executeAsOneOrNull()

    /** Records that [fingerprint]'s kept data lives under [id]; the first ID recorded wins. */
    fun register(id: String, fingerprint: Fingerprint) {
        kept.keptQueries.registerContent(id, fingerprint.hex)
    }

    /**
     * Maps tag dumps kept before this mapping existed, from their kept block 0: local
     * work only, idempotent. A dump whose block 0 is not kept is left unmapped; it is
     * still found under its own key.
     *
     * @return dumps mapped.
     */
    fun backfill(): Int {
        var mapped = 0
        // Committed in chunks: one transaction per row would cost a sync each.
        for (chunk in kept.keptQueries
            .unregistered()
            .executeAsList()
            .chunked(500)) {
            kept.transaction {
                for (id in chunk) {
                    val size = sizeOf(id) ?: continue
                    val first =
                        if (size == 0L) {
                            ByteArray(0)
                        } else {
                            kept.keptQueries
                                .blocksBetween(id, 0, 0)
                                .executeAsOneOrNull()
                                ?.data_
                        }
                    if (first == null || first.size.toLong() != minOf(size, BlockFile.BLOCK.toLong())) {
                        continue
                    }
                    register(id, Fingerprint.of(size, first))
                    mapped++
                }
            }
        }
        return mapped
    }

    /** The size within a `locator|size|modified_at` key; the locator may itself contain `|`. */
    private fun sizeOf(id: String): Long? = id.substringBeforeLast('|', "").substringAfterLast('|').toLongOrNull()
}
