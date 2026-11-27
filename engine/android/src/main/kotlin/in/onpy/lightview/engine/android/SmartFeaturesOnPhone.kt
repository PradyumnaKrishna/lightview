// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.content.Context
import android.os.StatFs
import android.os.SystemClock
import android.util.Log
import `in`.onpy.lightview.engine.android.preview.AndroidPreviewCodec
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.ml.Analysis
import `in`.onpy.lightview.engine.ml.Component
import `in`.onpy.lightview.engine.ml.DerivedStore
import `in`.onpy.lightview.engine.ml.ModelCatalog
import `in`.onpy.lightview.engine.ml.ModelFetcher
import `in`.onpy.lightview.engine.ml.ModelRuntime
import `in`.onpy.lightview.engine.ml.Models
import `in`.onpy.lightview.engine.ml.PassCount
import `in`.onpy.lightview.engine.ml.PassId
import `in`.onpy.lightview.engine.ml.People
import `in`.onpy.lightview.engine.ml.PhoneLoad
import `in`.onpy.lightview.engine.ml.PixelDecoder
import `in`.onpy.lightview.engine.ml.SmartFeatures
import `in`.onpy.lightview.engine.preview.PreviewFiles
import `in`.onpy.lightview.engine.user.FaceKey
import `in`.onpy.lightview.engine.user.PersonChoices
import `in`.onpy.lightview.engine.work.Activity
import `in`.onpy.lightview.engine.work.WorkAttempts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Clock
import kotlin.time.Duration.Companion.minutes

class SmartFeaturesOnPhone internal constructor(
    private val context: Context,
    private val database: CatalogDatabase,
    private val derivedStore: DerivedStore,
    personChoices: PersonChoices,
    private val peopleChanges: Flow<Long>,
    files: PreviewFiles,
    catalog: ModelCatalog,
    hosts: Set<String>,
    schemes: Set<String>,
    runtime: ModelRuntime,
    pixels: PixelDecoder,
    phone: PhoneLoad,
    attempts: WorkAttempts,
    activity: Activity,
    clock: Clock,
    settings: () -> EngineSettings,
    private val updateSettings: suspend ((EngineSettings) -> EngineSettings) -> EngineSettings,
    askAnalysis: () -> Unit,
    peopleChanged: () -> Unit,
    private val scope: CoroutineScope,
) {
    private val models = Models(File(context.noBackupFilesDir, MODELS), catalog)

    val features =
        SmartFeatures(
            catalog,
            models,
            ModelFetcher(
                models,
                freeBytes = { StatFs(context.noBackupFilesDir.path).availableBytes },
                hosts = hosts,
                schemes = schemes,
            ),
            derivedStore,
            consented = { it.id in settings().licencesAccepted },
            changed = askAnalysis,
        )

    /** Model downloads as the user's own work, in the foreground with their notification. */
    val downloads = ModelDownloads(features, OwnerTasks(context), scope)

    /**
     * Who is in which photo, and the user's changes to people: its mirror is made again
     * whenever faces or choices about people change ([recover]); each change is synced soon.
     */
    val people = People(derivedStore, database, personChoices, changed = peopleChanged, models = catalog)

    private val crops = FaceCrops(File(context.cacheDir, "faces"), files)

    internal val stage =
        Analysis(
            database,
            derivedStore,
            catalog,
            models,
            runtime,
            pixels,
            files,
            attempts,
            activity,
            clock,
            unloadable = features::unloadable,
            phone = phone,
            timing = { Log.i(AndroidPreviewCodec.PERF_TAG, it) },
        )

    /** What each pass of analysis has left and has done, again after every change that could alter it. */
    val counts: Flow<Map<PassId, PassCount>> get() = stage.countChanges()

    /**
     * Gives memory back when Android asks the app to (it is in the background). The stage opens
     * its sessions for a slice and closes them with it, so none sits idle: only the graph
     * caches are dropped, and the next update reads them again.
     */
    fun trimMemory() = derivedStore.dropCaches()

    /** Removes [component]'s models and everything analysis found with them; false while it downloads. */
    suspend fun remove(component: Component): Boolean = withContext(Dispatchers.IO) { features.remove(component) }

    /** Records that the user accepted [component]'s model licence on this phone. */
    suspend fun acceptLicence(component: Component) {
        updateSettings { it.copy(licencesAccepted = it.licencesAccepted + component.id) }
    }

    /** [face]'s round picture, cut from its photo's kept preview; null while there is none. */
    suspend fun faceImage(face: FaceKey): File? =
        withContext(Dispatchers.IO) { people.contentOf(face.toString())?.let { crops.crop(face, it) } }

    /** Run once per process, before any work. */
    internal fun recover() {
        // What models no longer offered found stays; a new pack version re-derives once downloaded.
        models.cleanUp()
        // The catalog's copy of what analysis did, which a rebuild leaves empty.
        derivedStore.mirror()
        // People's mirror: now, at once after a choice about people (here or synced), and while
        // analysis keeps adding faces at most every REGROUP_EVERY, so regrouping doesn't take the
        // CPU from analysis batch after batch. A failed pass (a bug) is logged, and the next
        // change tries again rather than ending them all.
        val regroup = Channel<Unit>(Channel.CONFLATED)
        scope.launch { peopleChanges.collect { regroup.send(Unit) } }
        scope.launch {
            derivedStore.facesChanges
                .drop(1)
                .sample(REGROUP_EVERY)
                .collect { regroup.send(Unit) }
        }
        scope.launch {
            for (ask in regroup) {
                try {
                    val started = SystemClock.elapsedRealtime()
                    people.refresh()
                    Log.i(AndroidPreviewCodec.PERF_TAG, "people regrouped ${SystemClock.elapsedRealtime() - started}ms")
                    crops.prune {
                        database.peopleQueries
                            .allFaces()
                            .executeAsList()
                            .map { it.face_key }
                    }
                } catch (e: Exception) {
                    EngineLog.error("people refresh failed", e)
                }
            }
        }
    }

    private companion object {
        val REGROUP_EVERY = 1.minutes
    }
}
