// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.pipeline

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.db.RepairTargets
import `in`.onpy.lightview.engine.io.BlockFile
import `in`.onpy.lightview.engine.preview.PreviewFiles
import `in`.onpy.lightview.engine.preview.PreviewProcessor
import `in`.onpy.lightview.engine.source.MediaKind
import `in`.onpy.lightview.engine.store.KeptStore
import `in`.onpy.lightview.engine.work.Derivations
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Clock
import java.time.Duration

/** The repairs the engine offers; the app names each and shows any offer. */
enum class RepairKind(
    /** Names the repair to the app, unchanged across versions: an offer is run by it. */
    val id: String,
) {
    /** Details and thumbnail made again from kept data. */
    Rederive("rederive"),

    /** The preview downloaded again; the kept one stays until the new one is written. */
    PreviewAgain("preview-again"),

    ExtraPreviews("extra-previews"),
    ;

    companion object {
        /** The kinds [ids] name; ids this version doesn't know are left out. */
        fun named(ids: Set<String>): Set<RepairKind> = entries.filterTo(mutableSetOf()) { it.id in ids }
    }
}

/** Where a repair applies. */
sealed interface RepairTarget {
    data class Items(val assetIds: Set<String>) : RepairTarget

    data object Library : RepairTarget
}

/**
 * A repair the engine can run for a target, with its cost: files touched, bytes it would
 * download (within the daily budget), bytes it frees, and bytes that would download again
 * should the freed data be needed. [recommended] ones start ticked.
 */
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
 * Each repair estimates what it costs and runs once confirmed; the stages that own the
 * data do the work, so a repair downloads only within the budget and never drops kept
 * data it has not replaced. Freeing space drops kept previews, only on the
 * user's word, with what it would cost to get back shown first.
 *
 * Files a complete walk found gone leave the phone only when the user deletes
 * them ([deleteGone]) or once gone for [GONE_FOR] ([deleteLongGone]): their catalog rows
 * and the kept data no present file uses. Never anything in the source, and never the
 * user's choices, kept by content fingerprint in user.db: they attach again if the
 * content comes back.
 *
 * Freed rows leave their database files as large until SQLite reuses the pages.
 *
 * @param again fetches previews again ([PreviewProcessor.again]).
 * @param previewWindow the capture time before which previews are outside the preview
 *   setting; null when none are (all kept, or only opened ones, which aren't recorded).
 * @param hidesFolders whether a folder of the library isn't shown here (`UserData.hidesFolders`):
 *   its files aren't in the catalog, so a gone file's kept data may be theirs too, and none
 *   is freed meanwhile.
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
    /** Forgets what smart features found in content that leaves the phone (`DerivedStore.forget`). */
    private val forgetAnalysis: (contentKeys: List<String>) -> Unit,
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

    /**
     * Runs [kinds] for [target]; the caller then starts work, which does the rest.
     *
     * @return files the repair touched.
     */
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
                // Free unless the dump or its first block isn't kept for this extractor:
                // then, at most, the headers are read again.
                downloadBytes =
                    items
                        .filter {
                            kept.dump(it.content_key)?.extractor_version != derivations.extractor ||
                                kept.firstBlock(it.content_key, it.size) == null
                        }.sumOf { minOf(it.size, BlockFile.BLOCK.toLong()) },
            ),
            RepairOffer(
                RepairKind.PreviewAgain,
                items.size,
                recommended = false,
                // A photo is read whole; a video as far as its frame, usually its start.
                downloadBytes =
                    items.sumOf {
                        if (MediaKind.fromDb(it.kind) == MediaKind.Video) {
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
                assetIds.chunked(CHUNK).forEach { db.previewQueries.rederiveDetails(it) }
                keys.chunked(CHUNK).forEach { db.previewQueries.rederiveThumbnails(it) }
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
        db.transaction { extra.chunked(CHUNK).forEach { db.previewQueries.forgetKeptMastersOf(it) } }
        kept.forgetMasters(extra, files::master)
        return extra.size
    }

    /**
     * Deletes the gone files [objectIds] (as `Issues.gone` lists them) from this phone, on
     * the user's word: their catalog rows, details and previews, and the kept data no
     * present file holds. Kept data a present file holds, or may hold (one of the same
     * size not read yet), stays. Files not gone (found again meanwhile) are left alone.
     * If a file comes back to the source, it is read again, and the user's choices attach.
     *
     * @return [GoneDeletion.Deleted] with the files deleted, or why nothing was: while a
     *   walk runs or a sweep is held, what is gone isn't settled.
     */
    suspend fun deleteGone(objectIds: Set<Long>): GoneDeletion =
        withContext(Dispatchers.IO) { forgetGone(objectIds.toList(), waitForMaybe = false) }

    /**
     * Deletes from this phone, as [deleteGone] does, the files gone for [GONE_FOR] or
     * longer: Drive's trash keeps files that long, and most that return do so within it.
     * A file whose content a present file of the same size, not read yet, may hold waits
     * until that is read. Nothing while a walk runs or a sweep is held.
     *
     * @return files deleted.
     */
    suspend fun deleteLongGone(): Int =
        withContext(Dispatchers.IO) {
            val ids = db.sourceObjectQueries.goneBefore(clock.instant().minus(GONE_FOR).toEpochMilli()).executeAsList()
            if (ids.isEmpty()) 0 else (forgetGone(ids, waitForMaybe = true) as? GoneDeletion.Deleted)?.files ?: 0
        }

    /**
     * Deletes the gone files among [ids] and the kept data no present file holds. With
     * [waitForMaybe], a file whose content a present file not read yet may hold is left
     * for later; without, it is deleted and its kept data stays.
     */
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
                        .chunked(CHUNK)
                        .flatMap { db.previewQueries.goneContent(it).executeAsList() }
                        .filterNot { waitForMaybe && (hidden || it.may_be_in_use) }
                val freed =
                    rows.filterNot { hidden || it.in_use || it.may_be_in_use }.map { it.content_key }.distinct()
                val thumbnails = freed.chunked(CHUNK).flatMap { db.previewQueries.thumbnailsOf(it).executeAsList() }
                rows.map { it.id }.chunked(CHUNK).forEach {
                    db.assetQueries.deleteOfObjects(it)
                    db.sourceObjectQueries.deleteAll(it)
                }
                freed.chunked(CHUNK).forEach {
                    db.previewQueries.forgetPreviewState(it)
                    db.backupQueries.forgetIgnored(it)
                }
                Triple(GoneDeletion.Deleted(rows.size), freed, thumbnails)
            }
        kept.forget(freed, files::master)
        forgetAnalysis(freed)
        thumbnails.forEach { files.thumbnail(it.content_key, it.thumb_tier!!, it.thumb_version!!).delete() }
        return outcome
    }

    private fun extraPreviews(window: Long?): List<String> =
        window?.let { db.previewQueries.mastersBefore(it).executeAsList() } ?: emptyList()

    private fun targets(assetIds: Set<String>) =
        assetIds
            .chunked(
                CHUNK,
            ).flatMap { db.previewQueries.repairTargets(it).executeAsList() }
            .distinctBy { it.content_key }

    companion object {
        private const val CHUNK = 500

        /** Drive's trash keeps files 30 days, and most that return do so within them. */
        val GONE_FOR: Duration = Duration.ofDays(30)
    }
}

/** What [Maintenance.deleteGone] did. */
sealed interface GoneDeletion {
    /** [files] deleted from this phone. */
    data class Deleted(val files: Int) : GoneDeletion

    /** Nothing: a walk is running, and may find the files again. */
    data object WalkRunning : GoneDeletion

    /** Nothing: a sweep waits for the user (Library health), so what is gone isn't settled. */
    data object SweepHeld : GoneDeletion
}
