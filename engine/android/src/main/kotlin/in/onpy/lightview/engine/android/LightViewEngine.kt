// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.WorkManager
import `in`.onpy.lightview.engine.android.source.DocumentTreeSource
import `in`.onpy.lightview.engine.android.work.IndexWork
import `in`.onpy.lightview.engine.budget.DownloadBudget
import `in`.onpy.lightview.engine.budget.MeteredMediaSource
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.kept.db.KeptDatabase
import `in`.onpy.lightview.engine.metadata.MetadataProcessor
import `in`.onpy.lightview.engine.metadata.ProcessReport
import `in`.onpy.lightview.engine.metadata.StopReason
import `in`.onpy.lightview.engine.scan.ScanReport
import `in`.onpy.lightview.engine.scan.Scanner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

/**
 * The library engine as seen by the app: folders, indexing, status and [timeline].
 *
 * One instance per process ([get]); the catalog has a single writer, and index
 * passes are serialised so the daily job and "Index now" never scan a folder twice
 * at once.
 *
 * @example
 *   val engine = LightViewEngine.get(context)   // off the main thread: opens databases
 *   engine.addFolder(treeUriFromPicker)          // persists read-only access, starts indexing
 *   engine.status().collect { render(it) }
 */
class LightViewEngine internal constructor(
    private val database: CatalogDatabase,
    private val kept: KeptDatabase,
    private val resolver: ContentResolver,
    private val settingsStore: SettingsStore,
    private val workManager: WorkManager,
    private val grants: UriGrants = ResolverUriGrants(resolver),
    /** Timestamps only; calendar days follow the device's zone at the time of use. */
    private val clock: Clock = Clock.systemUTC(),
) {
    private val indexLock = Mutex()
    private val statusFeed = StatusFeed(database, settingsStore, workManager)

    /** Read-only views of the catalog for browsing. */
    val timeline = Timeline(database)

    /**
     * Adds a folder chosen with `ACTION_OPEN_DOCUMENT_TREE` and starts indexing it.
     *
     * Only read access is persisted, even though the picker also grants write.
     * Picking a folder already in the library re-persists its grant and indexes it
     * again; this is how access is restored after it was revoked.
     */
    suspend fun addFolder(treeUri: Uri): AddFolderResult {
        try {
            grants.persistRead(treeUri)
        } catch (_: SecurityException) {
            return AddFolderResult.GrantRejected
        }
        val result =
            withContext(Dispatchers.IO) {
                val root = treeUri.toString()
                database.transactionWithResult<AddFolderResult> {
                    database.librarySourceQueries.byRoot(SOURCE_KIND_SAF, root).executeAsOneOrNull()?.let {
                        return@transactionWithResult AddFolderResult.AlreadyAdded(it)
                    }
                    database.librarySourceQueries.insert(SOURCE_KIND_SAF, root, displayNameOf(treeUri), clock.millis())
                    AddFolderResult.Added(database.librarySourceQueries.lastInsertedId().executeAsOne())
                }
            }
        if (result !is AddFolderResult.GrantRejected) indexNow()
        return result
    }

    /**
     * Removes a folder, its catalog entries and its persisted grant. Does not wait for
     * a running index pass, which skips folders removed while it runs.
     */
    suspend fun removeFolder(sourceId: Long): RemoveFolderResult {
        val root =
            withContext(Dispatchers.IO) {
                database.transactionWithResult<String?> {
                    val root =
                        database.librarySourceQueries
                            .byId(sourceId)
                            .executeAsOneOrNull()
                            ?.root
                    if (root != null) {
                        database.librarySourceQueries.deleteAssetsOf(sourceId)
                        database.librarySourceQueries.delete(sourceId)
                    }
                    root
                }
            } ?: return RemoveFolderResult.NotFound
        // Folder roots are unique, so no other folder relies on this grant.
        grants.release(Uri.parse(root))
        return RemoveFolderResult.Removed
    }

    /** Starts an index pass now unless one is already queued or running. */
    suspend fun indexNow() = IndexWork.runNow(workManager, settingsStore.current())

    /** Queues another pass to continue metadata work left by the current one. */
    suspend fun continueIndexing() = IndexWork.continueLater(workManager, settingsStore.current())

    /** Ensures the daily pass is scheduled without moving an existing schedule. */
    suspend fun ensureScheduled() =
        IndexWork.scheduleDaily(workManager, settingsStore.current(), ExistingPeriodicWorkPolicy.KEEP)

    /** Sets the daily download budget and reschedules the daily pass. */
    suspend fun setDailyBudget(bytes: Long): SetBudgetResult {
        if (bytes <= 0) return SetBudgetResult.InvalidBudget
        reschedule(settingsStore.update { it.copy(dailyBudgetBytes = bytes) })
        return SetBudgetResult.Updated
    }

    /** Restricts daily and on-demand indexing to unmetered networks, or lifts it. */
    suspend fun setWifiOnly(wifiOnly: Boolean) = reschedule(settingsStore.update { it.copy(wifiOnly = wifiOnly) })

    private fun reschedule(settings: EngineSettings) =
        IndexWork.scheduleDaily(workManager, settings, ExistingPeriodicWorkPolicy.UPDATE)

    /** Live status. Emits on catalog changes (including each committed scan batch), settings and work state. */
    fun status(): Flow<EngineStatus> = statusFeed.flow()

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
                val scanner = Scanner(database, clock)
                val scans =
                    database.librarySourceQueries.all().executeAsList().mapNotNull { source ->
                        if (!stillPresent(source.id)) return@mapNotNull null
                        scanner.scan(source.id, DocumentTreeSource(resolver, Uri.parse(source.root)))
                    }

                val budget =
                    DownloadBudget(database, settingsStore.current().dailyBudgetBytes, Clock.systemDefaultZone())
                val processor = MetadataProcessor(database, kept, clock, ZoneId.systemDefault())
                val metadata =
                    database.librarySourceQueries.all().executeAsList().map { source ->
                        val reading = MeteredMediaSource(DocumentTreeSource(resolver, Uri.parse(source.root)), budget)
                        processor.process(source.id, reading, budget) { clock.instant() < deadline }
                    }
                IndexResult(scans, metadata)
            }
        }

    /** A folder may be removed while a pass runs; [removeFolder] does not wait for it. */
    private fun stillPresent(sourceId: Long) = database.librarySourceQueries.byId(sourceId).executeAsOneOrNull() != null

    private fun displayNameOf(treeUri: Uri): String {
        val documentId = DocumentsContract.getTreeDocumentId(treeUri)
        val documentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)
        return resolver
            .query(documentUri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
            ?: documentId
    }

    companion object {
        private const val SOURCE_KIND_SAF = "saf"

        @Volatile private var instance: LightViewEngine? = null

        /** The process-wide engine, created on first use. Opens databases: call off the main thread. */
        fun get(context: Context): LightViewEngine =
            instance ?: synchronized(this) {
                instance ?: create(context.applicationContext).also { instance = it }
            }

        private fun create(context: Context): LightViewEngine {
            val (catalog, kept) = EngineDatabases.open(context)
            return LightViewEngine(
                database = catalog,
                kept = kept,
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

/** Outcome of [LightViewEngine.addFolder]. */
sealed interface AddFolderResult {
    data class Added(val sourceId: Long) : AddFolderResult

    /** The folder was already in the library; nothing changed. */
    data class AlreadyAdded(val sourceId: Long) : AddFolderResult

    /** The picker's URI carried no persistable read grant. */
    data object GrantRejected : AddFolderResult
}

/** Outcome of [LightViewEngine.removeFolder]. */
sealed interface RemoveFolderResult {
    data object Removed : RemoveFolderResult

    data object NotFound : RemoveFolderResult
}

/** Outcome of [LightViewEngine.setDailyBudget]. */
enum class SetBudgetResult { Updated, InvalidBudget }
