// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.browse.timeline

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.data.db.IN_CHUNK
import `in`.onpy.lightview.engine.library.scan.Sweep
import `in`.onpy.lightview.engine.source.PhoneItem
import `in`.onpy.lightview.engine.source.PhoneSource
import `in`.onpy.lightview.engine.source.TrashMove
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext

/** The phone's own items moved to and from Android's trash, only through `LightViewEngine.trash` and its dialog. */
class PhoneTrash internal constructor(
    private val db: CatalogDatabase,
    private val contents: TrashContents,
    private val sweep: Sweep,
    private val io: CoroutineContext,
) {
    /**
     * Records the phone's own among [assetIds] as moved into Android's trash, back out, or deleted; the others are left
     * alone, and so is what isn't in the trash when deleting. [confirm] is given the files and must return true only
     * once Android has moved them, after its dialog. The catalog follows at once.
     *
     * @return how many moved; 0 when the user said no.
     */
    suspend fun trash(assetIds: List<String>, move: TrashMove, confirm: suspend (List<PhoneItem>) -> Boolean): Int {
        val phoneFiles =
            withContext(io) {
                val movable = if (move == TrashMove.Delete) assetIds.intersect(contents.ids()) else assetIds
                movable.chunked(IN_CHUNK).flatMap { db.sourceObjectQueries.phoneFilesOf(it).executeAsList() }
            }
        if (phoneFiles.isEmpty()) return 0
        // Android 16 (API 36) enforces a 2,000-URI cap per trash request.
        var moved = 0
        for (batch in phoneFiles.chunked(TRASH_BATCH)) {
            val items = batch.map { PhoneItem(PhoneSource.idOf(it.locator), it.kind) }
            if (!confirm(items)) break
            withContext(io) { sweep.trashed(batch.map { it.id }, move) }
            moved += batch.size
        }
        return moved
    }

    private companion object {
        const val TRASH_BATCH = 1_000
    }
}
