// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.kept.db.KeptDatabase
import `in`.onpy.lightview.engine.preview.PreviewFiles
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.work.WorkAttempts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant

/**
 * Files the pipeline is retrying, has set aside, or cannot use, and folders the latest
 * walk could not list, for the user to see and act on (the app's "Problem files" sheet).
 *
 * Everything is read from the catalog's `problems` query over `work_attempt` and the
 * final failure records, the same rows that decide what the pipeline works on, so
 * this list never disagrees with the work or the status count.
 *
 * @param retryMasters makes the masters of these contents due again
 *   ([in.onpy.lightview.engine.preview.PreviewProcessor.retryMasters]).
 * @param afterRetry starts work for files synced again; called once that is recorded.
 */
class Problems internal constructor(
    private val db: CatalogDatabase,
    private val kept: KeptDatabase,
    private val files: PreviewFiles,
    private val maxAttempts: Int,
    private val retryMasters: (contentKeys: List<String>) -> Unit,
    private val afterRetry: suspend () -> Unit,
) {
    /** Every problem, ignored ones included (flagged), newest attempt first. */
    suspend fun list(): List<Problem> =
        withContext(Dispatchers.IO) {
            db.workQueries
                .problems()
                .executeAsList()
                .map { row ->
                    val kind = ProblemKind.fromDb(row.problem)
                    val preview = db.previewQueries.stateOf(row.content_key).executeAsOneOrNull()
                    Problem(
                        assetId = row.asset_id,
                        kind = kind,
                        stage = WorkAttempts.Stage.fromDb(row.stage),
                        name = row.name,
                        folder = row.parent_path,
                        size = row.size,
                        isVideo = row.kind == "video",
                        thumbnailPath =
                            preview?.thumb_tier?.let {
                                files
                                    .thumbnail(
                                        row.content_key,
                                        it,
                                        preview.thumb_version!!,
                                    ).path
                            },
                        thumbHash = preview?.thumbhash,
                        attempts = row.attempts,
                        maxAttempts = maxAttempts,
                        cause = row.error?.let(ProblemCause::fromDb),
                        detail =
                            when (kind) {
                                ProblemKind.Undecodable -> {
                                    kept.keptQueries
                                        .masterFor(row.content_key)
                                        .executeAsOneOrNull()
                                        ?.failure
                                }

                                else -> {
                                    row.detail
                                }
                            },
                        lastAttemptAt = row.last_attempt_at?.let(Instant::ofEpochMilli),
                        nextAttemptAt = row.next_attempt_at?.let(Instant::ofEpochMilli),
                        ignored = row.ignored,
                        hidden = row.hidden,
                    )
                }.sortedByDescending { it.lastAttemptAt }
        }

    /**
     * Folders the latest ended walk of each library folder could not list, by folder
     * and path. Files in them may have been deleted unnoticed, and new ones not found,
     * until a walk lists them; indexing again retries them.
     */
    suspend fun folders(): List<UnlistedFolder> =
        withContext(Dispatchers.IO) {
            db.walkQueries.unlisted().executeAsList().map {
                UnlistedFolder(
                    folderId = it.source_id,
                    folderName = it.display_name,
                    path = it.path,
                    // Always set on a failed folder; nullable because listed folders clear it.
                    error = it.error?.let(SourceError::valueOf) ?: SourceError.Unknown,
                    at = it.finished_at?.let(Instant::ofEpochMilli),
                )
            }
        }

    /**
     * Reads the given files again from the cloud as if they were new: their details and
     * header blocks, then their preview, each with a full set of attempts. What was kept
     * for them is dropped first; their content keys, and so the user's choices, stay.
     * Works for any file, whatever its problem or none (the viewer's "Sync again"), but
     * one whose problem the user ignores, which stays untouched until unignored. The
     * user asked, so it is worth the bandwidth, and work starts at once.
     *
     * @return how many of [assetIds] are synced again; the rest are ignored.
     */
    suspend fun syncAgain(assetIds: List<String>): Int {
        if (assetIds.isEmpty()) return 0
        var synced = 0
        withContext(Dispatchers.IO) {
            for (requested in assetIds.chunked(CHUNK)) {
                val chunk =
                    requested -
                        db.workQueries
                            .ignoredAssets(requested)
                            .executeAsList()
                            .toSet()
                if (chunk.isEmpty()) continue
                synced += chunk.size
                val keys = db.previewQueries.contentKeysOf(chunk).executeAsList()
                kept.transaction {
                    kept.keptQueries.forgetDumps(keys)
                    kept.keptQueries.forgetBlocks(keys)
                }
                db.transaction {
                    db.assetMetadataQueries.readAgain(chunk)
                    db.workQueries.retryAssets(chunk)
                }
                retryMasters(keys)
            }
        }
        if (synced > 0) afterRetry()
        return synced
    }

    /** Syncs every file with a problem the user does not ignore again. */
    suspend fun retryAll() {
        syncAgain(withContext(Dispatchers.IO) { db.workQueries.problemAssets().executeAsList() })
    }

    /**
     * Stops counting the given items as needing attention, and stops retrying them.
     * They stay listed as ignored, and come back if their file changes (new content).
     */
    suspend fun ignore(assetIds: List<String>) {
        if (assetIds.isEmpty()) return
        withContext(Dispatchers.IO) {
            db.transaction {
                db.workQueries.ignoreAttempts(assetIds)
                db.workQueries.parkAssets(assetIds)
                db.workQueries.ignoreUnreadable(assetIds)
                db.workQueries.ignoreUndecodable(assetIds)
            }
        }
    }

    /** Counts the given items as needing attention again; set-aside ones stay set aside until retried. */
    suspend fun unignore(assetIds: List<String>) {
        if (assetIds.isEmpty()) return
        withContext(Dispatchers.IO) { db.workQueries.unignore(assetIds) }
    }
}

/** One file in the problem list. */
data class Problem(
    val assetId: String,
    val kind: ProblemKind,
    /** The stage that failed: reading details (metadata) or making the preview (master). */
    val stage: WorkAttempts.Stage,
    val name: String,
    val folder: String,
    val size: Long,
    val isVideo: Boolean,
    val thumbnailPath: String?,
    val thumbHash: ByteArray?,
    /** Attempts so far; null for final problems, which are not retried. */
    val attempts: Long?,
    val maxAttempts: Int,
    /** What the last attempt hit; null for final problems, whose reason is [detail]. */
    val cause: ProblemCause?,
    /** The technical message: the source's error, the parser's or the decoder's reason. */
    val detail: String?,
    val lastAttemptAt: Instant?,
    /** When it is tried again; null when it is not retried. */
    val nextAttemptAt: Instant?,
    val ignored: Boolean,
    /** The user hid this file; the app shows it only behind the device credential. */
    val hidden: Boolean,
)

/** A folder inside a library folder that could not be listed; see [Problems.folders]. */
data class UnlistedFolder(
    val folderId: Long,
    /** The library folder's name. */
    val folderName: String,
    /** Below the library folder; empty for the library folder itself. */
    val path: String,
    /** What listing it hit. */
    val error: SourceError,
    /** When the walk that failed to list it ended. */
    val at: Instant?,
)

enum class ProblemKind(val dbValue: String) {
    /** Failed, and tried again after a backoff. */
    Waiting("waiting"),

    /** Failed every attempt; tried again only when the user asks or the file changes. */
    SetAside("setAside"),

    /** Its details (metadata) cannot be parsed; it shows by its file date. */
    Unreadable("unreadable"),

    /** This phone cannot decode it, so it has no preview. */
    Undecodable("undecodable"),
    ;

    companion object {
        fun fromDb(value: String): ProblemKind = entries.first { it.dbValue == value }
    }
}

/** What a retrying item's last attempt hit. */
enum class ProblemCause {
    /** Gone since it was listed; the next complete listing hides it. */
    NotFound,

    /** It changed while it was read. */
    Changed,

    /** Reading it failed while the source otherwise worked (for example, a block that won't decrypt). */
    ReadFailed,

    /** The app was closed or ran out of memory while working on it. */
    Interrupted,

    /** Any other source error. */
    Other,
    ;

    companion object {
        fun fromDb(value: String): ProblemCause =
            when (value) {
                WorkAttempts.INTERRUPTED -> Interrupted
                SourceError.NotFound.name -> NotFound
                SourceError.Changed.name -> Changed
                SourceError.ReadFailed.name -> ReadFailed
                else -> Other
            }
    }
}

/** Asset IDs per `IN` list, well under SQLite's variable limit. */
private const val CHUNK = 500
