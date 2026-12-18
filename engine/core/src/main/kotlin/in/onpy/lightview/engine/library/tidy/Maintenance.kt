// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.tidy
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.db.RepairTargets
import `in`.onpy.lightview.engine.data.db.IN_CHUNK
import `in`.onpy.lightview.engine.data.identity.Fingerprint
import `in`.onpy.lightview.engine.data.kept.KeptStore
import `in`.onpy.lightview.engine.data.kept.PreviewFiles
import `in`.onpy.lightview.engine.library.previews.PreviewProcessor
import `in`.onpy.lightview.engine.source.BlockFile
import `in`.onpy.lightview.engine.source.MediaKind
import `in`.onpy.lightview.engine.work.Derivations
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Clock
import java.time.Duration

enum class RepairKind(
    /** Unchanged across versions: an offer is run by it. */
    val id: String,
) {
    Rederive("rederive"),

    /** The preview downloaded again; the kept one stays until the new one is written. */
    PreviewAgain("preview-again"),
    ;

    companion object {
        fun named(ids: Set<String>): Set<RepairKind> = entries.filterTo(mutableSetOf()) { it.id in ids }
    }
}

data class RepairOffer(val kind: RepairKind, val files: Int, val recommended: Boolean, val downloadBytes: Long)

/**
 * The stages that own the data do a repair's work, so it stays within the budget and never drops
 * kept data it has not replaced. Deleting gone files never drops the user's choices: they are kept
 * by content, so they attach again if the content comes back.
 *
 * @param hidesFolders a hidden folder's files aren't in the catalog, so no kept data is freed meanwhile.
 * @param archivedBefore the fingerprints archived before a time, in epoch millis.
 * @param unignore makes every problem of the content keys count again.
 */
class Maintenance(
    private val db: CatalogDatabase,
    private val kept: KeptStore,
    private val files: PreviewFiles,
    private val derivations: Derivations,
    private val again: (contentKeys: List<String>) -> Unit,
    private val clock: Clock,
    private val hidesFolders: () -> Boolean,
    private val forgetAnalysis: (contentKeys: List<String>) -> Unit,
    private val archivedBefore: (Long) -> List<Fingerprint>,
    private val unignore: (contentKeys: List<String>) -> Unit,
) {
    suspend fun offers(assetIds: Set<String>): List<RepairOffer> =
        withContext(Dispatchers.IO) { itemOffers(targets(assetIds)) }

    /** The caller then starts work, which does the rest. */
    suspend fun run(assetIds: Set<String>, kinds: Set<RepairKind>): Int =
        withContext(Dispatchers.IO) { repairItems(assetIds, kinds) }

    private fun itemOffers(items: List<RepairTargets>): List<RepairOffer> {
        if (items.isEmpty()) return emptyList()
        return listOf(
            RepairOffer(
                RepairKind.Rederive,
                items.size,
                recommended = true,
                // Free unless no current dump is kept: then, at most, the headers are read again.
                downloadBytes =
                    items
                        .filterNot { item -> kept.dump(item.content_key)?.let(derivations::reuses) == true }
                        .sumOf { minOf(it.size, BlockFile.BLOCK.toLong()) },
            ),
            RepairOffer(
                RepairKind.PreviewAgain,
                items.size,
                recommended = false,
                // A photo is read whole; a video as far as its frame, usually its start.
                downloadBytes =
                    items.sumOf {
                        if (it.kind == MediaKind.Video) {
                            minOf(it.size, PreviewProcessor.VIDEO_RESERVATION_BYTES)
                        } else {
                            it.size
                        }
                    },
            ),
        )
    }

    private fun repairItems(assetIds: Set<String>, kinds: Set<RepairKind>): Int {
        val keys = targets(assetIds).map { it.content_key }
        if (RepairKind.Rederive in kinds) {
            db.transaction {
                assetIds.chunked(IN_CHUNK).forEach { db.previewQueries.rederiveDetails(it) }
                keys.chunked(IN_CHUNK).forEach { db.previewQueries.rederiveThumbnails(it) }
            }
        }
        if (RepairKind.PreviewAgain in kinds) {
            again(keys)
            // Found in the preview being replaced: analysed again from the new one.
            forgetAnalysis(keys)
        }
        return keys.size
    }

    /** Kept data a present file holds, or may hold (one of the same size not read yet), stays. */
    suspend fun deleteGone(objectIds: Set<Long>): GoneDeletion =
        withContext(Dispatchers.IO) { forgetGone(objectIds.toList(), waitForMaybe = false) }

    /** A file whose content an unread present file of the same size may hold waits until it is read. */
    suspend fun deleteLongGone(): Int =
        withContext(Dispatchers.IO) {
            val ids = goneBefore()
            if (ids.isEmpty()) 0 else (forgetGone(ids, waitForMaybe = true) as? GoneDeletion.Deleted)?.files ?: 0
        }

    fun anyLongGone(): Boolean = goneBefore().isNotEmpty()

    private fun goneBefore() =
        db.sourceObjectQueries.goneBefore(clock.instant().minus(GONE_FOR).toEpochMilli()).executeAsList()

    private fun forgetGone(ids: List<Long>, waitForMaybe: Boolean): GoneDeletion {
        // The catalog first, in one transaction with the check that no walk runs: a crash
        // after it leaves only kept data no row names, never a row naming data that is gone.
        val (outcome, freed, thumbnails) =
            db.transactionWithResult {
                val unsettled = db.previewQueries.goneUnsettled().executeAsOne()
                if (unsettled.walking) {
                    return@transactionWithResult Triple(
                        GoneDeletion.WalkRunning,
                        emptyList(),
                        emptyList(),
                    )
                }
                if (unsettled.held) {
                    return@transactionWithResult Triple(
                        GoneDeletion.SweepHeld,
                        emptyList(),
                        emptyList(),
                    )
                }
                // A folder hidden here may hold any content: as if a file not read yet held it.
                val hidden = hidesFolders()
                val rows =
                    ids
                        .chunked(IN_CHUNK)
                        .flatMap { db.previewQueries.goneContent(it).executeAsList() }
                        .filterNot { waitForMaybe && (hidden || it.may_be_in_use) }
                val freed =
                    rows.filterNot { hidden || it.in_use || it.may_be_in_use }.map { it.content_key }.distinct()
                val thumbnails = freed.chunked(IN_CHUNK).flatMap { db.previewQueries.thumbnailsOf(it).executeAsList() }
                rows.map { it.id }.chunked(IN_CHUNK).forEach {
                    db.assetQueries.deleteOfObjects(it)
                    db.sourceObjectQueries.deleteAll(it)
                }
                freed.chunked(IN_CHUNK).forEach { db.previewQueries.forgetPreviewState(it) }
                Triple(GoneDeletion.Deleted(rows.size), freed, thumbnails)
            }
        unignore(freed)
        kept.forget(freed, files::master)
        forgetAnalysis(freed)
        thumbnails.forEach { files.thumbnail(it.content_key, it.thumb_tier!!, it.thumb_version!!).delete() }
        return outcome
    }

    /**
     * Content archived [ARCHIVED_FOR] loses its master. Its tile stays, and so do the user's mark,
     * what analysis found (so unarchiving needs no analysis again), the tag dump and the embedded
     * thumbnail (so a catalog rebuild needs no download and still has a tile). Content unarchived since has its preview
     * downloaded again, within the daily limit, as work then does.
     *
     * @return the content cleaned up or brought back.
     */
    suspend fun settleArchive(): Int =
        withContext(Dispatchers.IO) {
            // The catalog first, then the kept data of all it says was cleaned, so what a crash
            // between the two left behind goes on the next settle.
            val (back, cleaned) =
                db.transactionWithResult {
                    val back = db.previewQueries.unarchivedCleaned().executeAsList()
                    back.chunked(IN_CHUNK).forEach { db.previewQueries.restoreCleaned(it) }
                    val cleaned = archiveDue()
                    cleaned.chunked(IN_CHUNK).forEach { db.previewQueries.cleanArchived(it) }
                    back to cleaned
                }
            kept.forgetArchived(db.previewQueries.cleanedContent().executeAsList(), files::master)
            back.size + cleaned.size
        }

    /** Only content unarchived since its master was cleaned up: its preview is downloaded again. */
    suspend fun restoreUnarchived(): Int =
        withContext(Dispatchers.IO) {
            db.transactionWithResult {
                val back = db.previewQueries.unarchivedCleaned().executeAsList()
                back.chunked(IN_CHUNK).forEach { db.previewQueries.restoreCleaned(it) }
                back.size
            }
        }

    fun anyUnarchived(): Boolean = db.previewQueries.anyUnarchived().executeAsOne()

    fun anyArchiveDue(): Boolean = archiveDue().isNotEmpty()

    private fun archiveDue(): List<String> =
        archivedBefore(clock.instant().minus(ARCHIVED_FOR).toEpochMilli())
            .map { it.hex }
            .chunked(IN_CHUNK)
            .flatMap { db.previewQueries.archivedContent(it).executeAsList() }
            .distinct()

    private fun targets(assetIds: Set<String>) =
        assetIds
            .chunked(
                IN_CHUNK,
            ).flatMap { db.previewQueries.repairTargets(it).executeAsList() }
            .distinctBy { it.content_key }

    companion object {
        /** Drive's trash keeps files 30 days, and most that return do so within them. */
        val GONE_FOR: Duration = Duration.ofDays(30)

        /** Archive is a bin: a month to take a choice back before the phone lets the item go. */
        val ARCHIVED_FOR: Duration = Duration.ofDays(30)
    }
}

sealed interface GoneDeletion {
    data class Deleted(val files: Int) : GoneDeletion

    /** A walk is running, and may find the files again. */
    data object WalkRunning : GoneDeletion

    /** A sweep waits for the user (Library health), so what is gone isn't settled. */
    data object SweepHeld : GoneDeletion
}
