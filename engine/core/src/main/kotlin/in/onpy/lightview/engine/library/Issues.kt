// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.preview.PreviewFiles
import `in`.onpy.lightview.engine.source.Cause
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.store.KeptStore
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
 * @param afterRetry starts work for files tried again; called once that is recorded.
 */
class Issues(
    private val db: CatalogDatabase,
    private val kept: KeptStore,
    private val files: PreviewFiles,
    private val maxAttempts: Int,
    private val retryMasters: (contentKeys: List<String>) -> Unit,
    private val afterRetry: suspend () -> Unit,
) {
    suspend fun counts(): Map<ProblemGroup, GroupCount> =
        withContext(Dispatchers.IO) {
            db.workQueries.problemCounts().executeAsList().associate {
                ProblemGroup.fromDb(it.grp) to GroupCount(files = it.shown.toInt(), hidden = it.hidden_files.toInt())
            }
        }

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
                        attempts = row.attempts,
                        maxAttempts = maxAttempts,
                        cause = row.error?.let(IssueCause::fromDb),
                        detail =
                            when (kind) {
                                IssueKind.Undecodable -> {
                                    kept.master(row.content_key)?.failure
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
     * Files complete walks no longer find, in library folder [sourceId] or in every one,
     * most recently gone first: hidden, never deleted, and back as they were if
     * a walk finds them again, so there is nothing to retry or ignore. Files the user
     * hid are counted apart, never named.
     */
    suspend fun gone(sourceId: Long? = null): GoneFiles =
        withContext(Dispatchers.IO) {
            val rows = db.sourceObjectQueries.gone(sourceId).executeAsList()
            GoneFiles(
                files =
                    rows.filterNot { it.hidden }.map {
                        // The query keeps only rows with it set; SQLDelight types the column nullable.
                        GoneFile(it.name, it.parent_path, it.size, Instant.ofEpochMilli(it.missing_since!!))
                    },
                hidden = rows.count { it.hidden },
            )
        }

    /** Nothing kept for the files is dropped, so a retry costs only what is still missing. */
    suspend fun retry(assetIds: List<String>): Int {
        var retried = 0
        withContext(Dispatchers.IO) {
            for (requested in assetIds.chunked(CHUNK)) {
                val chunk =
                    requested -
                        db.workQueries
                            .ignoredAssets(requested)
                            .executeAsList()
                            .toSet()
                if (chunk.isEmpty()) continue
                retried += chunk.size
                db.workQueries.retryAssets(chunk)
                retryMasters(db.previewQueries.contentKeysOf(chunk).executeAsList())
            }
        }
        if (retried > 0) afterRetry()
        return retried
    }

    suspend fun list(group: ProblemGroup): List<Issue> = list().filter { it.group == group && !it.hidden }

    suspend fun retry(group: ProblemGroup): Int = retry(list().filter { it.group == group }.map { it.assetId })

    suspend fun retryAll() {
        retry(withContext(Dispatchers.IO) { db.workQueries.problemAssets().executeAsList() })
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

    suspend fun ignore(group: ProblemGroup, ignored: Boolean) {
        val chosen = list().filter { it.group == group }.map { it.assetId }
        if (ignored) ignore(chosen) else unignore(chosen)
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
    /** Null for final problems, which are not retried. */
    val attempts: Long?,
    val maxAttempts: Int,
    val cause: IssueCause?,
    val detail: String?,
    val lastAttemptAt: Instant?,
    val nextAttemptAt: Instant?,
    val ignored: Boolean,
    /** The app shows hidden files only behind the device credential. */
    val hidden: Boolean,
) {
    val ownerCause: Cause
        get() =
            when (cause) {
                IssueCause.NotFound, IssueCause.Changed, IssueCause.ReadFailed, null -> Cause.Unreadable
                IssueCause.Interrupted, IssueCause.Other -> Cause.Unknown
            }

    val group: ProblemGroup
        get() =
            if (ignored) {
                ProblemGroup.Ignored
            } else {
                when (kind) {
                    IssueKind.Waiting -> ProblemGroup.Waiting
                    IssueKind.SetAside -> ProblemGroup.SetAside
                    IssueKind.Unreadable -> ProblemGroup.Unreadable
                    IssueKind.Undecodable -> ProblemGroup.NoPreview
                }
            }
}

/** A file complete walks no longer find, at [folder] below its library folder, gone [since]. */
data class GoneFile(val name: String, val folder: String, val size: Long, val since: Instant)

data class GoneFiles(val files: List<GoneFile>, val hidden: Int)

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

enum class ProblemGroup(val dbValue: String) {
    Waiting("waiting"),
    SetAside("setAside"),
    Unreadable("unreadable"),

    NoPreview("undecodable"),
    Ignored("ignored"),
    ;

    companion object {
        fun fromDb(value: String): ProblemGroup = entries.first { it.dbValue == value }
    }
}

/** [hidden] files are counted apart, so they are never named. */
data class GroupCount(val files: Int, val hidden: Int)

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
