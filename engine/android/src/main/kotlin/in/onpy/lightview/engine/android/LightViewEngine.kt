// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkQuery
import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import `in`.onpy.lightview.engine.android.source.DocumentTreeSource
import `in`.onpy.lightview.engine.android.work.IndexWork
import `in`.onpy.lightview.engine.budget.DownloadBudget
import `in`.onpy.lightview.engine.budget.MeteredMediaSource
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.openCatalog
import `in`.onpy.lightview.engine.catalog.openKept
import `in`.onpy.lightview.engine.kept.db.KeptDatabase
import `in`.onpy.lightview.engine.metadata.MediaRules
import `in`.onpy.lightview.engine.metadata.MetadataProcessor
import `in`.onpy.lightview.engine.metadata.ProcessReport
import `in`.onpy.lightview.engine.metadata.StopReason
import `in`.onpy.lightview.engine.metadata.TagReader
import `in`.onpy.lightview.engine.scan.ScanReport
import `in`.onpy.lightview.engine.scan.Scanner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import `in`.onpy.lightview.engine.catalog.db.FolderStatus as FolderStatusRow

/**
 * The library engine as seen by the app: folders, indexing, status and [timeline].
 *
 * One instance per process ([get]); the catalog has a single writer, and index
 * passes are serialised so the daily job and "Index now" never scan a folder twice
 * at once.
 *
 * @example
 *   val engine = LightViewEngine.get(context)
 *   engine.addFolder(treeUriFromPicker)   // persists read-only access, starts indexing
 *   engine.status().collect { render(it) }
 */
class LightViewEngine internal constructor(
    private val database: CatalogDatabase,
    private val kept: KeptDatabase,
    private val resolver: ContentResolver,
    private val settingsStore: SettingsStore,
    private val workManager: WorkManager,
    private val grants: UriGrants = ResolverUriGrants(resolver),
    private val clock: Clock = Clock.systemDefaultZone(),
) {
    private val indexLock = Mutex()

    /** Read-only views of the catalog for browsing. */
    val timeline = Timeline(database)

    /**
     * Adds a folder chosen with `ACTION_OPEN_DOCUMENT_TREE` and starts indexing it.
     *
     * Only read access is persisted, even though the picker also grants write.
     *
     * @return the new library source ID.
     * @throws SecurityException when the URI carries no persistable grant.
     */
    suspend fun addFolder(treeUri: Uri): Long {
        grants.persistRead(treeUri)
        val id =
            withContext(Dispatchers.IO) {
                val name = displayNameOf(treeUri)
                database.transactionWithResult {
                    database.librarySourceQueries.insert(SOURCE_KIND_SAF, treeUri.toString(), name, clock.millis())
                    database.librarySourceQueries.lastInsertedId().executeAsOne()
                }
            }
        indexNow()
        return id
    }

    /** Removes a folder, its catalog entries and its persisted grant. */
    suspend fun removeFolder(sourceId: Long) {
        indexLock.withLock {
            val root =
                withContext(Dispatchers.IO) {
                    database.transactionWithResult {
                        val root =
                            database.librarySourceQueries
                                .all()
                                .executeAsList()
                                .firstOrNull { it.id == sourceId }
                                ?.root
                        database.librarySourceQueries.deleteAssetsOf(sourceId)
                        database.librarySourceQueries.delete(sourceId)
                        root
                    }
                }
            root?.let { grants.release(Uri.parse(it)) }
        }
    }

    /** Starts an index pass now unless one is already queued or running. */
    suspend fun indexNow() = IndexWork.runNow(workManager, settingsStore.current())

    /** Queues another pass to continue metadata work left by the current one. */
    suspend fun continueIndexing() = IndexWork.continueLater(workManager, settingsStore.current())

    /** Ensures the daily pass is scheduled without moving an existing schedule. */
    suspend fun ensureScheduled() =
        IndexWork.scheduleDaily(workManager, settingsStore.current(), ExistingPeriodicWorkPolicy.KEEP)

    /** Changes settings and reschedules the daily pass so new constraints apply. */
    suspend fun updateSettings(transform: (EngineSettings) -> EngineSettings): EngineSettings {
        val updated = settingsStore.update(transform)
        IndexWork.scheduleDaily(workManager, updated, ExistingPeriodicWorkPolicy.UPDATE)
        return updated
    }

    /** Live status. Emits on catalog changes (including each committed scan batch), settings and work state. */
    fun status(): Flow<EngineStatus> =
        combine(
            database.librarySourceQueries
                .folderStatus()
                .asFlow()
                .mapToList(Dispatchers.IO),
            database.downloadUsageQueries
                .recent()
                .asFlow()
                .mapToList(Dispatchers.IO),
            database.assetMetadataQueries
                .progress(TagReader.EXTRACTOR_VERSION, MediaRules.RULES_VERSION)
                .asFlow()
                .mapToList(Dispatchers.IO),
            settingsStore.settings,
            workManager.getWorkInfosFlow(
                WorkQuery.fromUniqueWorkNames(IndexWork.DAILY, IndexWork.NOW, IndexWork.CONTINUE),
            ),
        ) { folders, usage, progress, settings, work ->
            val today = LocalDate.now(clock).toString()
            val progressBySource = progress.associateBy { it.source_id }
            EngineStatus(
                folders =
                    folders.map { row ->
                        val p = progressBySource[row.id]
                        row.toFolderStatus(pending = p?.pending ?: 0, unreadable = p?.unreadable ?: 0)
                    },
                indexing = work.any { it.state == WorkInfo.State.RUNNING },
                nextDailyRunAt =
                    work
                        .firstOrNull { it.periodicityInfo != null }
                        ?.nextScheduleTimeMillis
                        ?.takeIf { it != Long.MAX_VALUE }
                        ?.let(Instant::ofEpochMilli),
                settings = settings,
                downloadedTodayBytes = usage.firstOrNull { it.day == today }?.bytes ?: 0,
            )
        }

    /**
     * One index pass, called by the index worker: scans every library folder, then
     * reads metadata for new and changed files within today's download budget.
     *
     * A folder whose grant was revoked or whose listing fails is recorded as such in
     * its scan run; the other folders are still processed. Metadata work stops at
     * [deadline] so the pass ends inside WorkManager's execution window.
     *
     * @return what happened; [IndexResult.moreWork] means the deadline cut metadata
     *   processing short and another pass should follow.
     */
    suspend fun indexAll(deadline: Instant = Instant.MAX): IndexResult =
        indexLock.withLock {
            withContext(Dispatchers.IO) {
                val sources = database.librarySourceQueries.all().executeAsList()
                val scanner = Scanner(database, clock)
                val scans = sources.map { scanner.scan(it.id, DocumentTreeSource(resolver, Uri.parse(it.root))) }

                val budget = DownloadBudget(database, settingsStore.current().dailyBudgetBytes, clock)
                val processor = MetadataProcessor(database, kept, clock, ZoneId.systemDefault())
                val metadata =
                    sources.map { source ->
                        val reading = MeteredMediaSource(DocumentTreeSource(resolver, Uri.parse(source.root)), budget)
                        processor.process(source.id, reading, budget) { clock.instant() < deadline }
                    }
                IndexResult(scans, metadata)
            }
        }

    private fun displayNameOf(treeUri: Uri): String {
        val documentId = DocumentsContract.getTreeDocumentId(treeUri)
        val documentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)
        return resolver
            .query(documentUri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
            ?: documentId
    }

    private fun FolderStatusRow.toFolderStatus(pending: Long, unreadable: Long) =
        FolderStatus(
            id = id,
            displayName = display_name,
            presentFiles = present,
            missingFiles = missing_now,
            pendingMetadata = pending,
            unreadableFiles = unreadable,
            lastScan =
                status?.let {
                    ScanSummary(
                        status = it,
                        startedAt = Instant.ofEpochMilli(started_at!!),
                        finishedAt = finished_at?.let(Instant::ofEpochMilli),
                        seen = seen ?: 0,
                        added = added ?: 0,
                        changed = changed ?: 0,
                        moved = moved ?: 0,
                        missing = missing ?: 0,
                        reappeared = reappeared ?: 0,
                        ignored = ignored ?: 0,
                        error = error,
                    )
                },
        )

    companion object {
        private const val SOURCE_KIND_SAF = "saf"
        private const val CATALOG_FILE = "catalog.db"
        private const val KEPT_FILE = "kept.db"

        @Volatile private var instance: LightViewEngine? = null

        /** The process-wide engine, created on first use. */
        fun get(context: Context): LightViewEngine =
            instance ?: synchronized(this) {
                instance ?: create(context.applicationContext).also { instance = it }
            }

        private fun create(context: Context): LightViewEngine {
            val driver =
                AndroidSqliteDriver(
                    schema = CatalogDatabase.Schema,
                    context = context,
                    name = CATALOG_FILE,
                    callback =
                        object : AndroidSqliteDriver.Callback(CatalogDatabase.Schema) {
                            override fun onConfigure(db: SupportSQLiteDatabase) {
                                db.setForeignKeyConstraintsEnabled(true)
                                db.enableWriteAheadLogging()
                            }
                        },
                    // The catalog holds decrypted file names; keep it out of device backups.
                    useNoBackupDirectory = true,
                )
            // Kept stores hold decrypted header bytes and must survive catalog rebuilds
            // and cache clearing, so they live beside the catalog, not in the cache.
            val keptDriver =
                AndroidSqliteDriver(
                    schema = KeptDatabase.Schema,
                    context = context,
                    name = KEPT_FILE,
                    callback =
                        object : AndroidSqliteDriver.Callback(KeptDatabase.Schema) {
                            override fun onConfigure(db: SupportSQLiteDatabase) {
                                db.enableWriteAheadLogging()
                            }
                        },
                    useNoBackupDirectory = true,
                )
            return LightViewEngine(
                database = openCatalog(driver),
                kept = openKept(keptDriver),
                resolver = context.contentResolver,
                settingsStore = SettingsStore(context),
                workManager = WorkManager.getInstance(context),
            )
        }
    }
}

/** Persisted URI permissions; separated so tests can use trees without a picker grant. */
internal interface UriGrants {
    fun persistRead(uri: Uri)

    fun release(uri: Uri)
}

private class ResolverUriGrants(private val resolver: ContentResolver) : UriGrants {
    override fun persistRead(uri: Uri) =
        resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)

    override fun release(uri: Uri) {
        // Releasing a grant that is already gone is harmless.
        runCatching { resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }
}

/** Outcome of one [LightViewEngine.indexAll] pass, per library folder. */
data class IndexResult(val scans: List<ScanReport>, val metadata: List<ProcessReport>) {
    val moreWork: Boolean get() = metadata.any { it.stop == StopReason.TimeUp }
}
