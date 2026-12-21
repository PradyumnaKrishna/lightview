// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.data.db.writing
import `in`.onpy.lightview.engine.source.SourceError
import java.time.Clock
import java.time.Duration

/**
 * Content that keeps failing waits out a growing backoff and is finally parked, instead of
 * being tried first on every pass and ending it.
 *
 * - [begin] counts the attempt before any read, so content that kills the process (a decoder
 *   crash, the low-memory killer) still uses up its attempts.
 * - Exactly one of [finish], [fail], [refund] or [defer] follows a [begin] that returns true:
 *   [fail] when the content failed while the source works, [refund] when the attempt says
 *   nothing about the content (the source went down, the pass stopped), [defer] when the
 *   content can't be read now.
 *
 * @param firstBackoff doubles with each attempt, up to [maxBackoff].
 */
class WorkAttempts(
    private val db: CatalogDatabase,
    private val clock: Clock,
    val maxAttempts: Int = 6,
    private val firstBackoff: Duration = Duration.ofMinutes(15),
    private val maxBackoff: Duration = Duration.ofHours(24),
) {
    /** False, counting nothing, when [assetId] is gone (its folder was removed since it was found due). */
    fun begin(stage: StageId, contentKey: String, assetId: String): Boolean {
        val now = clock.millis()
        return db.writing {
            if (!db.workQueries.assetExists(assetId).executeAsOne()) return@writing false
            val attempts = (db.workQueries.attemptOf(stage.dbValue, contentKey).executeAsOneOrNull() ?: 0) + 1
            db.workQueries.beginAttempt(stage.dbValue, contentKey, assetId, attempts, now, now + backoff(attempts))
            true
        }
    }

    fun finish(stage: StageId, contentKey: String, assetId: String) {
        db.workQueries.finishAttempt(stage.dbValue, contentKey, assetId)
    }

    fun fail(stage: StageId, contentKey: String, error: SourceError, detail: String?) {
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

    fun refund(stage: StageId, contentKey: String) {
        db.writing {
            db.workQueries.refundAttempt(clock.millis(), stage.dbValue, contentKey)
            db.workQueries.dropSpentAttempt(stage.dbValue, contentKey)
        }
    }

    /**
     * The content couldn't be read now, which says nothing of it: the attempt keeps its count, so its backoff
     * grows, but records no error, so it never parks and never shows as a problem.
     */
    fun defer(stage: StageId, contentKey: String) {
        db.workQueries.deferAttempt(stage.dbValue, contentKey)
    }

    /** Call only when the engine opens: attempts still open then died with their process. */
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

        internal fun stageFromDb(value: String): StageId =
            DB_VALUES.entries.firstOrNull { it.value == value }?.key ?: error("unknown attempt stage '$value'")

        // The names these stages had before StageId, frozen in work_attempt, problem_ignored and the choice log.
        private val DB_VALUES =
            mapOf(StageId.Details to "metadata", StageId.Previews to "master", StageId.Analysis to "analysis")

        internal val KEPT: Set<StageId> = DB_VALUES.keys

        private val StageId.dbValue: String get() = requireNotNull(DB_VALUES[this]) { "$this keeps no attempts" }

        private const val MAX_DETAIL = 500
    }
}
