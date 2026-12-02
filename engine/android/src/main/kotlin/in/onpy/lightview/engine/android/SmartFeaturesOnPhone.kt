// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.content.Context
import android.os.StatFs
import android.os.SystemClock
import android.util.Log
import app.cash.sqldelight.coroutines.asFlow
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
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Clock
import java.util.concurrent.Executors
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
    private val inFront: () -> Boolean,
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
    val people =
        People(
            derivedStore,
            database,
            personChoices,
            changed = peopleChanged,
            timing = { Log.i(AndroidPreviewCodec.PERF_TAG, it) },
            models = catalog,
        )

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
            work = backgroundThread("lightview-analysis"),
        )

    /** What each pass of analysis has left and has done, for screens: at most every [Analysis.COUNTS_EVERY]. */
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

    fun trimMemory() {
        scope.launch(Dispatchers.IO) { stage.release() }
        derivedStore.dropCaches()
    }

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
        // analysis adds faces, no sooner after the last began than REGROUP_EVERY (REGROUP_AWAY
        // with the app away, as no screen shows People then) or REGROUP_SHARE times its
        // duration, whichever is longer, so regrouping stays a tenth of the time at most. A
        // failed pass (a bug) is logged, and the next change tries again.
        val regroup = Channel<Unit>(Channel.CONFLATED)
        val lastStarted = AtomicLong(0)
        val lastTook = AtomicLong(0)

        fun notBefore() =
            lastStarted.get() +
                maxOf(
                    (if (inFront()) REGROUP_EVERY else REGROUP_AWAY).inWholeMilliseconds,
                    REGROUP_SHARE * lastTook.get(),
                )
        scope.launch { peopleChanges.collect { regroup.send(Unit) } }
        // A switch's faces left move with each batch the Analysis stage keeps.
        scope.launch { stage.saved.collect { features.refresh() } }

        fun regroupAfter(changes: Flow<*>) =
            scope.launch {
                changes.drop(1).conflate().collect {
                    // Re-read the deadline: a regroup under way moves it, and so does the app coming back.
                    while (true) {
                        val wait = notBefore() - SystemClock.elapsedRealtime()
                        if (wait <= 0) break
                        delay(minOf(wait, REGROUP_EVERY.inWholeMilliseconds))
                    }
                    // Counted from the ask: changes landing before the regroup starts would find the old start.
                    lastStarted.set(SystemClock.elapsedRealtime())
                    regroup.send(Unit)
                }
            }
        regroupAfter(derivedStore.facesChanges)
        // A rebuilt or restored catalog comes back item by item after start, and its people with it.
        regroupAfter(database.assetQueries.contentCount().asFlow())
        // The last faces a run adds wait for no sample: the moment nothing is left, group them.
        scope.launch {
            stage.saved
                .filter { it.settled && it.batches > 0 }
                .distinctUntilChanged()
                .collect { regroup.send(Unit) }
        }
        scope.launch(backgroundThread("lightview-regroup")) {
            delay(START_GRACE)
            for (ask in regroup) {
                try {
                    val started = SystemClock.elapsedRealtime()
                    // Until it ends, the last one's duration counts, so one under way holds the sampler.
                    lastStarted.set(started)
                    people.refresh()
                    lastTook.set(SystemClock.elapsedRealtime() - started)
                    crops.prune(people::faceKeys)
                } catch (e: Exception) {
                    EngineLog.error("people refresh failed", e)
                }
            }
        }
    }

    private companion object {
        val REGROUP_EVERY = 1.minutes
        val REGROUP_AWAY = 5.minutes
        const val REGROUP_SHARE = 10L
    }
}

// Java priority 4 is ART's background level (nice 10), so analysis takes only the CPU the UI leaves.
// FaceGraph's helpers copy it, and ONNX Runtime's pool threads take the opening thread's nice value.
private fun backgroundThread(name: String) =
    Executors
        .newSingleThreadExecutor { task ->
            Thread(task, name).apply {
                priority = Thread.NORM_PRIORITY - 1
                isDaemon = true
            }
        }.asCoroutineDispatcher()
