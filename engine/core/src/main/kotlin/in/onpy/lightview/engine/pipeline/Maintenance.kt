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

    /** Kept data of content removed from Drive, after a complete walk. */
    GoneFiles("gone-files"),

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
 * Repairs the user starts (F7): each estimates what it costs and runs once confirmed;
 * the stages that own the data do the work, so a repair downloads only within the
 * budget and never drops kept data it has not replaced. Freeing space is the
 * one repair that drops kept data, only on the user's word, with what it would cost to
 * get back shown first: the engine never deletes kept data by itself.
 *
 * Freed rows leave their database files as large until SQLite reuses the pages.
 *
 * @param again fetches previews again ([PreviewProcessor.again]).
 * @param previewWindow the capture time before which previews are outside the preview
 *   setting; null when none are (all kept, or only opened ones, which aren't recorded).
 */
class Maintenance(
    private val db: CatalogDatabase,
    private val kept: KeptStore,
    private val files: PreviewFiles,
    private val derivations: Derivations,
    private val again: (contentKeys: List<String>) -> Unit,
    private val previewWindow: suspend () -> Long?,
    private val clock: Clock,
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

    private fun libraryOffers(window: Long?): List<RepairOffer> =
        buildList {
            val gone = gone()
            if (gone.isNotEmpty()) {
                val usage = kept.usage(gone)
                add(
                    RepairOffer(
                        RepairKind.GoneFiles,
                        gone.size,
                        true,
                        freedBytes = usage.bytes,
                        comesBackBytes = usage.cost,
                    ),
                )
            }
            val extra = extraPreviews(window)
            if (extra.isNotEmpty()) {
                val usage = kept.masterUsage(extra)
                add(
                    RepairOffer(
                        RepairKind.ExtraPreviews,
                        extra.size,
                        false,
                        freedBytes = usage.bytes,
                        comesBackBytes = usage.cost,
                    ),
                )
            }
        }

    private fun repairItems(assetIds: Set<String>, kinds: Set<RepairKind>): Int {
        val keys = targets(assetIds).map { it.content_key }
        if (RepairKind.Rederive in kinds) {
            db.transaction {
                assetIds.chunked(CHUNK).forEach { db.previewQueries.rederiveDetails(it) }
                keys.chunked(CHUNK).forEach { db.previewQueries.rederiveThumbnails(it) }
            }
        }
        if (RepairKind.PreviewAgain in kinds) again(keys)
        return keys.size
    }

    private fun freeSpace(kinds: Set<RepairKind>, window: Long?): Int {
        // Worked out again now: a walk may have found the files since the offer.
        val gone = if (RepairKind.GoneFiles in kinds) gone() else emptyList()
        val extra = if (RepairKind.ExtraPreviews in kinds) extraPreviews(window) else emptyList()
        val thumbnails = gone.chunked(CHUNK).flatMap { db.previewQueries.thumbnailsOf(it).executeAsList() }
        // The catalog first: a crash after it leaves kept data a later offer finds again,
        // never a catalog naming kept data that is gone.
        db.transaction {
            gone.chunked(CHUNK).forEach { db.previewQueries.forgetPreviewState(it) }
            extra.chunked(CHUNK).forEach { db.previewQueries.forgetKeptMastersOf(it) }
        }
        kept.forget(gone, files::master)
        kept.forgetMasters(extra, files::master)
        thumbnails.forEach { files.thumbnail(it.content_key, it.thumb_tier!!, it.thumb_version!!).delete() }
        return gone.size + extra.size
    }

    private fun gone(): List<String> =
        db.previewQueries.goneContent(clock.instant().minus(GONE_FOR).toEpochMilli()).executeAsList()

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
