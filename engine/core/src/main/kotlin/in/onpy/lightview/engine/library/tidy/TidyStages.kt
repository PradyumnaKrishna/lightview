// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.tidy

import `in`.onpy.lightview.engine.data.kept.KeptStore
import `in`.onpy.lightview.engine.library.LibraryWork
import `in`.onpy.lightview.engine.library.details.PlaceProcessor
import `in`.onpy.lightview.engine.library.previews.Thumbnails
import `in`.onpy.lightview.engine.source.PhoneMedia
import `in`.onpy.lightview.engine.work.Pipeline
import `in`.onpy.lightview.engine.work.StageId
import java.time.Clock
import java.time.Duration
import java.time.Instant

internal class DeriveStage(
    private val library: LibraryWork,
    private val places: PlaceProcessor,
    private val archived: ArchivedPreviews,
    private val thumbnails: Thumbnails,
    clock: Clock,
    private val refreshSearchWords: () -> Unit,
) : Pipeline.Stage {
    override val id = StageId.Derive

    @Volatile private var deriveDue = false

    /** Derive work no write marks due, such as places left by a slice the process died in. */
    private val deriveLook = DailyLook(clock) { places.anyPending() }

    /** Raised from the walk, details and the phone's index, on their threads: what derives from the catalog is due. */
    fun catalogChanged() {
        deriveDue = true
    }

    override suspend fun pending(): Pipeline.Pending? {
        val left = library.counts().thumbnails.toInt()
        if (deriveLook.found()) deriveDue = true
        val due = left > 0 || deriveDue || archived.anyUnarchived()
        return Pipeline.Pending(left).takeIf { due }
    }

    override suspend fun slice(keepGoing: () -> Boolean): Pipeline.Slice = slice(keepGoing, Pipeline.Progress.NONE)

    override suspend fun slice(keepGoing: () -> Boolean, progress: Pipeline.Progress): Pipeline.Slice {
        deriveDue = false
        // At once, as the user waits for it; expiry is Tidy's.
        archived.restoreUnarchived()
        places.process(keepGoing)
        // After details and places, so the first search after indexing has its words ready.
        refreshSearchWords()
        if (!keepGoing()) {
            // Places may be left; thumbnails left are counted.
            deriveDue = true
            return Pipeline.Slice.More
        }
        for (sourceId in library.remote()) {
            val report = thumbnails.deriveThumbnails(sourceId, keepGoing) { progress.done() }
            report.storageFull?.let { return library.storageFull(it) }
            if (!report.finished) return Pipeline.Slice.More
        }
        return Pipeline.Slice.Done
    }
}

/** Housekeeping nothing hurries, apart from the work that shows the library. */
internal class TidyStage(
    private val retention: Retention,
    private val archived: ArchivedPreviews,
    private val kept: KeptStore,
    private val phone: PhoneMedia,
    private val upkeep: DatabaseUpkeep,
    clock: Clock,
) : Pipeline.Stage {
    override val id = StageId.Tidy

    @Volatile private var tidyDue = false

    private val tidyLook =
        DailyLook(clock) {
            retention.anyLongGone(phone) ||
                archived.anyDue() ||
                kept.restoredSince() != null ||
                retention.orphans.any() ||
                kept.wantsCompacting() ||
                upkeep.anyDue()
        }

    /** Restored data waits for walks to settle whether any file takes it ([Retention.dropUnmatched]). */
    fun walked() {
        if (kept.restoredSince() != null) tidyDue = true
    }

    /** Its results left space in `derived.db`, given back without waiting for the daily look. */
    fun featureRemoved() {
        if (upkeep.wantsCompacting()) tidyDue = true
    }

    override suspend fun pending(): Pipeline.Pending? {
        if (tidyLook.found()) tidyDue = true
        return Pipeline.Pending(null).takeIf { tidyDue }
    }

    // A VACUUM in compaction makes writers of its database in other lanes wait for it; on the charger only.
    override suspend fun slice(keepGoing: () -> Boolean): Pipeline.Slice {
        tidyDue = false
        retention.deleteLongGone(phone)
        archived.settle()
        upkeep.pruneHistory()
        if (!kept.compact(keepGoing) || !upkeep.compact(keepGoing)) {
            tidyDue = true
            return Pipeline.Slice.More
        }
        retention.dropUnmatched()
        retention.orphans.drop()
        // Last, so the statistics are of what is left.
        upkeep.optimize()
        return Pipeline.Slice.Done
    }
}

/** What no write marks due, looked for at most once a day as it reads much of a database. */
private class DailyLook(private val clock: Clock, private val look: () -> Boolean) {
    @Volatile private var lookedAt: Instant? = null

    fun found(): Boolean {
        val now = clock.instant()
        if (lookedAt?.let { now < it + EVERY } == true) return false
        lookedAt = now
        return look()
    }

    private companion object {
        val EVERY: Duration = Duration.ofDays(1)
    }
}
