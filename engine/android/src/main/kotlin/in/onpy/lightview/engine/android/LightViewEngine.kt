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
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.openCatalog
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
import `in`.onpy.lightview.engine.catalog.db.FolderStatus as FolderStatusRow

/**
 * The library engine as seen by the app: folders, indexing and status.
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
    private val resolver: ContentResolver,
    private val settingsStore: SettingsStore,
    private val workManager: WorkManager,
    private val grants: UriGrants = ResolverUriGrants(resolver),
    private val clock: Clock = Clock.systemDefaultZone(),
) {
    private val indexLock = Mutex()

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
    fun indexNow() = IndexWork.runNow(workManager)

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
            settingsStore.settings,
            workManager.getWorkInfosFlow(WorkQuery.fromUniqueWorkNames(IndexWork.DAILY, IndexWork.NOW)),
        ) { folders, usage, settings, work ->
            val today = LocalDate.now(clock).toString()
            EngineStatus(
                folders = folders.map { it.toFolderStatus() },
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
     * Scans every library folder once. Called by the index worker.
     *
     * A folder whose grant was revoked or whose listing fails is recorded as such in
     * its scan run; the other folders are still scanned.
     */
    suspend fun indexAll(): List<ScanReport> =
        indexLock.withLock {
            withContext(Dispatchers.IO) {
                val scanner = Scanner(database, clock)
                database.librarySourceQueries.all().executeAsList().map { source ->
                    scanner.scan(source.id, DocumentTreeSource(resolver, Uri.parse(source.root)))
                }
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

    private fun FolderStatusRow.toFolderStatus() =
        FolderStatus(
            id = id,
            displayName = display_name,
            presentFiles = present,
            missingFiles = missing_now,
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
            return LightViewEngine(
                database = openCatalog(driver),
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
