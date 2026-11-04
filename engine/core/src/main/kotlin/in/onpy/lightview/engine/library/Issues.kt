// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library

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
 * walk could not list, for the user to see and act on (the app's Sync issues page).
 *
 * Everything is read from the catalog's `problems` query over `work_attempt` and the
 * final failure records, the same rows that decide what the pipeline works on, so
 * this list never disagrees with the work or the status count.
 *
 * @param retryMasters makes the masters of these contents due again
 *   ([in.onpy.lightview.engine.preview.PreviewProcessor.retryMasters]).
 * @param afterRetry starts work for files synced again; called once that is recorded.
 */
class Issues(
    private val db: CatalogDatabase,
    private val kept: KeptDatabase,
    private val files: PreviewFiles,
    private val maxAttempts: Int,
    private val retryMasters: (contentKeys: List<String>) -> Unit,
    private val afterRetry: suspend () -> Unit,
) {
    /** Every problem, ignored ones included (flagged), newest attempt first. */
    suspend fun list(): List<Issue> =
        withContext(Dispatchers.IO) {
            db.workQueries
                .problems()
                .executeAsList()
                .map { row ->
                    val kind = IssueKind.fromDb(row.problem)
                    val preview = db.previewQueries.stateOf(row.content_key).executeAsOneOrNull()
                    Issue(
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
                        cause = row.error?.let(IssueCause::fromDb),
                        detail =
                            when (kind) {
                                IssueKind.Undecodable -> {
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

    suspend fun unignore(assetIds: List<String>) {
        if (assetIds.isEmpty()) return
        withContext(Dispatchers.IO) { db.workQueries.unignore(assetIds) }
    }
}

data class Issue(
    val assetId: String,
    val kind: IssueKind,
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
    val cause: IssueCause?,
    val detail: String?,
    val lastAttemptAt: Instant?,
    val nextAttemptAt: Instant?,
    val ignored: Boolean,
    /** The app shows hidden files only behind the device credential. */
    val hidden: Boolean,
)

data class UnlistedFolder(
    val folderId: Long,
    val folderName: String,
    val path: String,
    val error: SourceError,
    val at: Instant?,
)

enum class IssueKind(val dbValue: String) {
    Waiting("waiting"),

    SetAside("setAside"),

    Unreadable("unreadable"),

    Undecodable("undecodable"),
    ;

    companion object {
        fun fromDb(value: String): IssueKind = entries.first { it.dbValue == value }
    }
}

enum class IssueCause {
    NotFound,

    Changed,

    ReadFailed,

    Interrupted,

    Other,
    ;

    companion object {
        fun fromDb(value: String): IssueCause =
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
