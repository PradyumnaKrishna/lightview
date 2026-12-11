// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.pipeline

import `in`.onpy.lightview.engine.catalog.IN_CHUNK
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.db.RepairTargets
import `in`.onpy.lightview.engine.io.BlockFile
import `in`.onpy.lightview.engine.preview.PreviewFiles
import `in`.onpy.lightview.engine.preview.PreviewProcessor
import `in`.onpy.lightview.engine.source.MediaKind
import `in`.onpy.lightview.engine.store.KeptStore
import `in`.onpy.lightview.engine.user.Fingerprint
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

    ExtraPreviews("extra-previews"),
    ;

    companion object {
        fun named(ids: Set<String>): Set<RepairKind> = entries.filterTo(mutableSetOf()) { it.id in ids }
    }
}

sealed interface RepairTarget {
    data class Items(val assetIds: Set<String>) : RepairTarget

    data object Library : RepairTarget
}

/** [comesBackBytes]: what would download again should the freed data be needed. */
data class RepairOffer(
    val kind: RepairKind,
    val files: Int,
    val recommended: Boolean,
    val downloadBytes: Long = 0,
    val freedBytes: Long = 0,
    val comesBackBytes: Long = 0,
)

/**
 * The stages that own the data do a repair's work, so it stays within the budget and never drops
 * kept data it has not replaced. Deleting gone files never drops the user's choices: they are kept
 * by content, so they attach again if the content comes back.
 *
 * @param previewWindow null when no previews are outside the preview setting.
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
    private val previewWindow: suspend () -> Long?,
    private val clock: Clock,
    private val hidesFolders: () -> Boolean,
    private val forgetAnalysis: (contentKeys: List<String>) -> Unit,
    private val archivedBefore: (Long) -> List<Fingerprint>,
    private val unignore: (contentKeys: List<String>) -> Unit,
) {
    suspend fun offers(target: RepairTarget): List<RepairOffer> =
        when (target) {
            is RepairTarget.Items -> {
                withContext(Dispatchers.IO) { itemOffers(targets(target.assetIds)) }
            }

            RepairTarget.Library -> {
                previewWindow().let { window ->
                    withContext(Dispatchers.IO) { libraryOffers(window) }
                }
            }
        }

    /** The caller then starts work, which does the rest. */
    suspend fun run(target: RepairTarget, kinds: Set<RepairKind>): Int =
        when (target) {
            is RepairTarget.Items -> {
                withContext(Dispatchers.IO) { repairItems(target.assetIds, kinds) }
            }

            RepairTarget.Library -> {
                previewWindow().let { window ->
                    withContext(Dispatchers.IO) { freeSpace(kinds, window) }
                }
            }
        }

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

    private fun libraryOffers(window: Long?): List<RepairOffer> {
        val extra = extraPreviews(window)
        if (extra.isEmpty()) return emptyList()
        val usage = kept.masterUsage(extra)
        return listOf(
            RepairOffer(
                RepairKind.ExtraPreviews,
                extra.size,
                false,
                freedBytes = usage.bytes,
                comesBackBytes = usage.cost,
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

    private fun freeSpace(kinds: Set<RepairKind>, window: Long?): Int {
        // Worked out again now: the setting may have changed since the offer.
        val extra = if (RepairKind.ExtraPreviews in kinds) extraPreviews(window) else emptyList()
        // The catalog first: a crash after it leaves kept data a later offer finds again,
        // never a catalog naming kept data that is gone.
        db.transaction { extra.chunked(IN_CHUNK).forEach { db.previewQueries.forgetKeptMastersOf(it) } }
        kept.forgetMadeMasters(extra, files::master)
        return extra.size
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

    fun anyUnarchived(): Boolean = db.previewQueries.anyUnarchived().executeAsOne()

    fun anyArchiveDue(): Boolean = archiveDue().isNotEmpty()

    private fun archiveDue(): List<String> =
        archivedBefore(clock.instant().minus(ARCHIVED_FOR).toEpochMilli())
            .map { it.hex }
            .chunked(IN_CHUNK)
            .flatMap { db.previewQueries.archivedContent(it).executeAsList() }
            .distinct()

    private fun extraPreviews(window: Long?): List<String> =
        window?.let { db.previewQueries.mastersBefore(it).executeAsList() } ?: emptyList()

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
