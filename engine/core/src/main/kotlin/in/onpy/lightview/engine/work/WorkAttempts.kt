// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.io.writing
import `in`.onpy.lightview.engine.source.SourceError
import java.time.Clock
import java.time.Duration

/**
 * Content that keeps failing waits out a growing backoff and is finally parked, instead of
 * being tried first on every pass and ending it.
 *
 * Contract:
 * - [begin] counts the attempt before any read and makes the content not due until
 *   its backoff passes, so content that kills the process (a decoder crash, the
 *   low-memory killer) still uses up its attempts.
 * - Exactly one of [finish], [fail] or [refund] follows a [begin] that returns:
 *   [finish] on any recorded outcome (derived, kept, unreadable, undecodable);
 *   [fail] when the content itself failed while the source works; [refund] when the
 *   attempt says nothing about the content (the source went down, the pass stopped).
 * - [closeInterrupted] runs when the engine opens: attempts still open then died
 *   with their process.
 *
 * Rows live in the catalog (`work_attempt`), which is rebuildable; losing them only
 * means set-aside content is tried again.
 *
 * @param maxAttempts attempts after which content is parked until the user retries
 *   it or it changes.
 * @param firstBackoff wait after the first attempt; it doubles with each attempt, up
 *   to [maxBackoff].
 */
class WorkAttempts(
    private val db: CatalogDatabase,
    private val clock: Clock,
    val maxAttempts: Int = 6,
    private val firstBackoff: Duration = Duration.ofMinutes(15),
    private val maxBackoff: Duration = Duration.ofHours(24),
) {
    /** Stages that read originals, and so can fail per item. */
    enum class Stage(val dbValue: String) {
        Metadata("metadata"),
        Master("master"),
        ;

        companion object {
            fun fromDb(value: String): Stage = entries.first { it.dbValue == value }
        }
    }

    /** Counts an attempt at [contentKey] of [assetId] and defers it until its backoff passes. */
    fun begin(stage: Stage, contentKey: String, assetId: String) {
        val now = clock.millis()
        db.writing {
            val attempts = (db.workQueries.attemptOf(stage.dbValue, contentKey).executeAsOneOrNull() ?: 0) + 1
            db.workQueries.beginAttempt(stage.dbValue, contentKey, assetId, attempts, now, now + backoff(attempts))
        }
    }

    /** The attempt ended with a recorded outcome; the content no longer needs this stage. */
    fun finish(stage: Stage, contentKey: String) {
        db.workQueries.finishAttempt(stage.dbValue, contentKey)
    }

    /** The content failed on its own; parked once it has used up [maxAttempts]. */
    fun fail(stage: Stage, contentKey: String, error: SourceError, detail: String?) {
        db.writing<Unit> {
            val attempts =
                db.workQueries.attemptOf(stage.dbValue, contentKey).executeAsOneOrNull() ?: return@writing
            db.workQueries.failAttempt(
                error = error.name,
                detail = detail?.take(MAX_DETAIL),
                parked = if (attempts >= maxAttempts) 1 else 0,
                stage = stage.dbValue,
                contentKey = contentKey,
            )
        }
    }

    /** The attempt said nothing about the content: undo it and make the content due now. */
    fun refund(stage: Stage, contentKey: String) {
        db.writing {
            db.workQueries.refundAttempt(clock.millis(), stage.dbValue, contentKey)
            db.workQueries.dropSpentAttempt(stage.dbValue, contentKey)
        }
    }

    /**
     * Marks attempts left open by a process that died, and sets aside content that has
     * used up its attempts that way; drops attempts at content files no longer hold.
     * Call only when the engine opens.
     */
    fun closeInterrupted() {
        db.transaction {
            db.workQueries.closeInterrupted(maxAttempts.toLong())
            db.workQueries.dropOutdatedAttempts()
        }
    }

    private fun backoff(attempts: Long): Long {
        val doublings = (attempts - 1).coerceIn(0, 20)
        return firstBackoff.multipliedBy(1L shl doublings.toInt()).coerceAtMost(maxBackoff).toMillis()
    }

    companion object {
        const val INTERRUPTED = "Interrupted"

        private const val MAX_DETAIL = 500
    }
}

/**
 * Records the derivation versions a stage works to, so the catalog's `*_due` views
 * (shared by work queries and status) know what "current" means. Each stage calls
 * its own before working; the engine records all of them when it opens.
 */
object WorkTargets {
    fun metadata(db: CatalogDatabase, extractorVersion: Long, rulesVersion: Long) {
        db.workQueries.setMetadataTarget(extractorVersion, rulesVersion)
    }

    fun thumbnails(db: CatalogDatabase, thumbVersion: Long) {
        db.workQueries.setThumbnailTarget(thumbVersion)
    }
}
