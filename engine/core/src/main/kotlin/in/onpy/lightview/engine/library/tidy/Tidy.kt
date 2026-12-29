// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.tidy
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.db.ThumbnailsOf
import `in`.onpy.lightview.engine.data.choices.FolderChoices
import `in`.onpy.lightview.engine.data.choices.IgnoredProblems
import `in`.onpy.lightview.engine.data.choices.Marks
import `in`.onpy.lightview.engine.data.db.IN_CHUNK
import `in`.onpy.lightview.engine.data.identity.ContentKey
import `in`.onpy.lightview.engine.data.kept.KeptStore
import `in`.onpy.lightview.engine.data.kept.PreviewFiles
import `in`.onpy.lightview.engine.library.previews.KeptMasters
import `in`.onpy.lightview.engine.library.previews.Masters
import `in`.onpy.lightview.engine.source.CRYPT_BLOCK_SIZE
import `in`.onpy.lightview.engine.source.MediaKind
import `in`.onpy.lightview.engine.source.PhoneAccess
import `in`.onpy.lightview.engine.source.PhoneMedia
import `in`.onpy.lightview.engine.source.PhoneSource
import `in`.onpy.lightview.engine.work.Derivations
import `in`.onpy.lightview.engine.work.WorkRequests
import `in`.onpy.lightview.engine.work.askFileWorkAgain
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
 * kept data it has not replaced. A phone file is read where it is and keeps no preview, so it is only
 * read again, by the phone's index, and costs no download. Blocks: call on IO.
 */
class Repairs internal constructor(
    private val db: CatalogDatabase,
    private val kept: KeptStore,
    private val keptMasters: KeptMasters,
    private val forgetAnalysis: (contentKeys: List<String>) -> Unit,
    private val work: WorkRequests,
    private val derivations: Derivations = Derivations(),
) {
    fun offers(assetIds: Set<String>): List<RepairOffer> = itemOffers(Targets(assetIds))

    fun repair(assetIds: Set<String>, kinds: Set<RepairKind>): Int {
        val targets = Targets(assetIds)
        val touched = repairItems(targets, kinds)
        if (touched > 0) work.askFileWorkAgain()
        if (RepairKind.Rederive in kinds && targets.onPhone) work.askPhone()
        return touched
    }

    private fun itemOffers(targets: Targets): List<RepairOffer> {
        val drive = targets.drive
        if (targets.all.isEmpty()) return emptyList()
        val rederive =
            RepairOffer(
                RepairKind.Rederive,
                targets.all.size,
                recommended = true,
                // Free unless no current dump is kept: then, at most, the headers are read again.
                downloadBytes =
                    drive
                        .filterNot { item -> kept.dump(item.content_key)?.let(derivations::reuses) == true }
                        .sumOf { minOf(it.size, CRYPT_BLOCK_SIZE.toLong()) },
            )
        if (drive.isEmpty()) return listOf(rederive)
        return listOf(
            rederive,
            RepairOffer(
                RepairKind.PreviewAgain,
                drive.size,
                recommended = false,
                // A photo is read whole; a video as far as its frame, usually its start.
                downloadBytes =
                    drive.sumOf {
                        if (it.kind == MediaKind.Video) {
                            minOf(it.size, Masters.VIDEO_RESERVATION_BYTES)
                        } else {
                            it.size
                        }
                    },
            ),
        )
    }

    private fun repairItems(targets: Targets, kinds: Set<RepairKind>): Int {
        var touched = emptySet<String>()
        if (RepairKind.Rederive in kinds) {
            val keys = targets.all.map { it.content_key }
            db.transaction {
                targets.assetIds.chunked(IN_CHUNK).forEach { db.previewQueries.rederiveDetails(it) }
                keys.chunked(IN_CHUNK).forEach { db.previewQueries.rederiveThumbnails(it) }
            }
            touched = keys.toSet()
        }
        if (RepairKind.PreviewAgain in kinds) {
            val keys = targets.drive.map { it.content_key }
            keptMasters.again(keys)
            // Found in the preview being replaced: analysed again from the new one.
            forgetAnalysis(keys)
            touched = touched + keys
        }
        return touched.size
    }

    private inner class Targets(val assetIds: Set<String>) {
        private val rows = assetIds.chunked(IN_CHUNK).flatMap { db.previewQueries.repairTargets(it).executeAsList() }

        val all = rows.distinctBy { it.content_key }

        val drive = rows.filterNot { it.on_phone }.distinctBy { it.content_key }

        val onPhone = rows.any { it.on_phone }
    }
}

/**
 * Lets gone files and restored data no file takes leave the phone, the catalog first. Marks stay: they are kept
 * by content, so they attach again if the content comes back. An ignored problem of content that leaves counts
 * again if the content returns. Blocks: call on IO.
 */
internal class Retention(
    private val db: CatalogDatabase,
    private val kept: KeptStore,
    private val files: PreviewFiles,
    private val folders: FolderChoices,
    private val problems: IgnoredProblems,
    private val forgetAnalysis: (contentKeys: List<String>) -> Unit,
    private val clock: Clock,
) {
    val orphans = Orphans(db, kept, files, folders)

    /** Kept data a present file holds, or may hold (one of the same size not read yet), stays. */
    fun deleteGone(objectIds: Set<Long>): GoneDeletion = forgetGone(objectIds.toList(), waitForMaybe = false)

    /** A file whose content an unread present file of the same size may hold waits until it is read. */
    fun deleteLongGone(phone: PhoneMedia): Int {
        val ids = goneBefore(phone)
        return if (ids.isEmpty()) 0 else (forgetGone(ids, waitForMaybe = true) as? GoneDeletion.Deleted)?.files ?: 0
    }

    fun anyLongGone(phone: PhoneMedia): Boolean = goneBefore(phone).isNotEmpty()

    /**
     * Runs only once every folder was walked in full and every listed file's header read: nothing
     * else could take the data then. Data the size of an unread file in a skipped folder is kept
     * (it may be that file, moved), and nothing is dropped while a library folder is hidden here.
     */
    fun dropUnmatched(): Int {
        val since = kept.restoredSince() ?: return 0
        if (folders.folded().hidesAny) return 0
        if (!db.backupQueries.settledSince(since).executeAsOne()) return 0
        val restored = kept.restoredIds()
        val used = restored.chunked(IN_CHUNK).flatMap { db.backupQueries.keysInUse(it).executeAsList() }.toSet()
        val skippedSizes =
            db.backupQueries
                .unreadSkippedSizes()
                .executeAsList()
                .toSet()
        val unmatched = restored.filter { it !in used && ContentKey.sizeOf(it) !in skippedSizes }
        val states = unmatched.chunked(IN_CHUNK).flatMap { db.previewQueries.thumbnailsOf(it).executeAsList() }
        db.transaction { unmatched.chunked(IN_CHUNK).forEach { db.previewQueries.forgetPreviewState(it) } }
        forget(unmatched, states)
        kept.settleRestored(used)
        return unmatched.size
    }

    /**
     * A phone file stays while Android's trash still lists it, and every phone file stays unless the app sees
     * all the phone's photos (the trash then reads empty, which says nothing) and the store answers.
     */
    private fun goneBefore(phone: PhoneMedia): List<Long> {
        val rows = db.sourceObjectQueries.goneBefore(clock.instant().minus(GONE_FOR).toEpochMilli()).executeAsList()
        val trashed =
            if (rows.any { it.on_phone } && phone.access == PhoneAccess.Full) {
                phone.trashed()?.keys?.mapTo(HashSet(), PhoneSource::locatorOf)
            } else {
                null
            }
        return rows.filter { !it.on_phone || (trashed != null && it.locator !in trashed) }.map { it.id }
    }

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
                val hidden = folders.folded().hidesAny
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
        forget(freed, thumbnails)
        return outcome
    }

    /** Kept data goes only after the catalog let [keys] go. */
    private fun forget(keys: List<String>, thumbnails: List<ThumbnailsOf>) {
        problems.unignore(keys)
        kept.forget(keys, files::master)
        forgetAnalysis(keys)
        files.deleteTiles(thumbnails)
    }

    companion object {
        /** Drive's trash keeps files 30 days, and most that return do so within them. */
        val GONE_FOR: Duration = Duration.ofDays(30)
    }
}

/**
 * The catalog's rows of content no file holds, as a folder removed leaves. Kept data and what analysis found stay, so
 * the rows are made again with no download if the content comes back. Blocks: call on IO.
 */
internal class Orphans(
    private val db: CatalogDatabase,
    private val kept: KeptStore,
    private val files: PreviewFiles,
    private val folders: FolderChoices,
) {
    fun any(): Boolean = settled() && (previews().isNotEmpty() || analysed().isNotEmpty())

    /** With their tiles. */
    fun drop() {
        if (!settled()) return
        val tiles =
            db.transactionWithResult {
                val previews = previews().chunked(IN_CHUNK)
                val tiles = previews.flatMap { db.previewQueries.thumbnailsOf(it).executeAsList() }
                previews.forEach { db.previewQueries.forgetPreviewState(it) }
                analysed().chunked(IN_CHUNK).forEach { db.analysisQueries.forgetAnalysisContent(it) }
                tiles
            }
        files.deleteTiles(tiles)
    }

    private fun previews() = db.previewQueries.orphanedPreviews().executeAsList()

    private fun analysed() = db.analysisQueries.orphanedAnalysis().executeAsList()

    /** As long as restored data, a hidden folder or a file not read yet may claim it, content isn't orphaned. */
    private fun settled(): Boolean =
        kept.restoredSince() == null && !folders.folded().hidesAny &&
            db.previewQueries.everyFileKnown().executeAsOne()
}

private fun PreviewFiles.deleteTiles(tiles: List<ThumbnailsOf>) =
    tiles.forEach { thumbnail(it.content_key, it.thumb_tier, it.thumb_version).delete() }

/** Blocks: call on IO. */
internal class ArchivedPreviews(
    private val db: CatalogDatabase,
    private val kept: KeptStore,
    private val files: PreviewFiles,
    private val marks: Marks,
    private val clock: Clock,
) {
    /**
     * Content archived [ARCHIVED_FOR] loses its master. Its tile stays, and so do the user's mark,
     * what analysis found (so unarchiving needs no analysis again), the tag dump and the embedded
     * thumbnail (so a catalog rebuild needs no download and still has a tile). Content unarchived since has its preview
     * downloaded again, within the daily limit, as work then does.
     *
     * @return the content cleaned up or brought back.
     */
    fun settle(): Int {
        // The catalog first, then the kept data of all it says was cleaned, so what a crash
        // between the two left behind goes on the next settle.
        val (back, cleaned) =
            db.transactionWithResult {
                val back = db.previewQueries.unarchivedCleaned().executeAsList()
                back.chunked(IN_CHUNK).forEach { db.previewQueries.restoreCleaned(it) }
                val cleaned = due()
                cleaned.chunked(IN_CHUNK).forEach { db.previewQueries.cleanArchived(it) }
                back to cleaned
            }
        kept.forgetArchived(db.previewQueries.cleanedContent().executeAsList(), files::master)
        return back.size + cleaned.size
    }

    /** Only content unarchived since its master was cleaned up: its preview is downloaded again. */
    fun restoreUnarchived(): Int =
        db.transactionWithResult {
            val back = db.previewQueries.unarchivedCleaned().executeAsList()
            back.chunked(IN_CHUNK).forEach { db.previewQueries.restoreCleaned(it) }
            back.size
        }

    fun anyUnarchived(): Boolean = db.previewQueries.anyUnarchived().executeAsOne()

    fun anyDue(): Boolean = due().isNotEmpty()

    private fun due(): List<String> =
        marks
            .archivedBefore(clock.instant().minus(ARCHIVED_FOR).toEpochMilli())
            .map { it.hex }
            .chunked(IN_CHUNK)
            .flatMap { db.previewQueries.archivedContent(it).executeAsList() }
            .distinct()

    companion object {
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
