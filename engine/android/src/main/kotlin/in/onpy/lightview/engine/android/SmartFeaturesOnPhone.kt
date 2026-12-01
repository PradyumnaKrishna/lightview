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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Clock
import java.util.concurrent.atomic.AtomicLong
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
    capable: () -> Boolean,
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
            mode = { settings().peopleMode },
            commit = { mode -> updateSettings { it.copy(peopleMode = mode) } },
            capable = capable,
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
            mode = { settings().peopleMode },
        )

    /** What each pass of analysis has left and has done, again after every change that could alter it. */
    val counts: Flow<Map<PassId, PassCount>> get() = stage.countChanges()

    fun accurateSeconds(counts: Map<PassId, PassCount>): Long {
        val first = counts[PassId.Faces] ?: return 0
        return SmartFeatures.accurateSeconds(
            first.total,
            first.done,
            counts[PassId.Refine]?.total,
            derivedStore.faceCount(),
        )
    }

    /**
     * Gives memory back when Android asks the app to (it is in the background). The stage opens
     * its sessions for a slice and closes them with it, so none sits idle: only the graph
     * caches are dropped, and the next update reads them again.
     */
    fun trimMemory() = derivedStore.dropCaches()

    suspend fun remove(component: Component): Boolean = withContext(Dispatchers.IO) { features.remove(component) }

    /** Records that the user accepted [component]'s model licence on this phone. */
    suspend fun acceptLicence(component: Component) {
        updateSettings { it.copy(licencesAccepted = it.licencesAccepted + component.id) }
    }

    /** Whether People is on: its models are installed and usable. */
    val peopleOn: Boolean
        get() = features.features.value.any { it.component == Component.People && it.state == SmartFeatures.State.On }

    /** [face]'s round picture, cut from its photo's kept preview; null while there is none. */
    suspend fun faceImage(face: FaceKey): File? =
        withContext(Dispatchers.IO) { people.contentOf(face.toString())?.let { crops.crop(face, it) } }

    /** Run once per process, before any work. */
    internal fun recover() {
        // What models no longer offered found stays; a new pack version re-derives once downloaded.
        models.cleanUp()
        features.tidy()
        scope.launch { features.leaveUnofferedMode() }
        // A catalog rebuild leaves its copy of what analysis did empty.
        derivedStore.mirror()
        // People's mirror: now, at once after a choice about people (here or synced), and while
        // analysis adds faces, no sooner after the last began than REGROUP_EVERY or REGROUP_SHARE
        // times its duration, whichever is longer, so regrouping stays a tenth of the time at
        // most. A failed pass (a bug) is logged, and the next change tries again.
        val regroup = Channel<Unit>(Channel.CONFLATED)
        val sampledNotBefore = AtomicLong(0)
        var lastTook = 0L
        scope.launch { peopleChanges.collect { regroup.send(Unit) } }
        // A switch's faces left move with each batch the Analysis stage keeps.
        scope.launch { counts.collect { features.refresh() } }
        scope.launch {
            derivedStore.facesChanges
                .drop(1)
                .conflate()
                .collect {
                    // Re-read the deadline: a regroup under way moves it.
                    while (true) {
                        val wait = sampledNotBefore.get() - SystemClock.elapsedRealtime()
                        if (wait <= 0) break
                        delay(wait)
                    }
                    regroup.send(Unit)
                }
        }
        // The last faces a run adds wait for no sample: the moment nothing is left, group them.
        scope.launch {
            counts
                .map { passes -> passes.values.all { it.left == 0 } }
                .distinctUntilChanged()
                .drop(1)
                .filter { it }
                .collect { regroup.send(Unit) }
        }
        scope.launch {
            delay(START_GRACE)
            for (ask in regroup) {
                try {
                    val started = SystemClock.elapsedRealtime()
                    // Known until it ends: the last one's duration, so one under way holds the sampler.
                    sampledNotBefore.set(started + maxOf(REGROUP_EVERY.inWholeMilliseconds, REGROUP_SHARE * lastTook))
                    people.refresh()
                    val took = SystemClock.elapsedRealtime() - started
                    lastTook = took
                    sampledNotBefore.set(started + maxOf(REGROUP_EVERY.inWholeMilliseconds, REGROUP_SHARE * took))
                    val faces = database.peopleQueries.allFaces().executeAsList()
                    Log.i(
                        AndroidPreviewCodec.PERF_TAG,
                        "people regrouped ${took}ms: ${faces.size} faces, " +
                            "${faces.mapNotNullTo(HashSet()) { it.group_id }.size} groups, " +
                            "${database.peopleQueries.persons().executeAsList().size} shown, " +
                            "${faces.count { it.person_id != null }} faces placed",
                    )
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
        const val REGROUP_SHARE = 10L
    }
}
