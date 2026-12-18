// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.smart

import android.content.Context
import android.graphics.Bitmap
import android.os.StatFs
import android.os.SystemClock
import app.cash.sqldelight.coroutines.asFlow
import `in`.onpy.lightview.engine.android.START_GRACE
import `in`.onpy.lightview.engine.android.engine
import `in`.onpy.lightview.engine.android.media.toPixels
import `in`.onpy.lightview.engine.android.phone.capable
import `in`.onpy.lightview.engine.android.platform.EngineLog
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.data.choices.PersonChoices
import `in`.onpy.lightview.engine.data.identity.FaceKey
import `in`.onpy.lightview.engine.data.kept.PreviewFiles
import `in`.onpy.lightview.engine.models.Component
import `in`.onpy.lightview.engine.models.ModelCatalog
import `in`.onpy.lightview.engine.models.ModelDownloads
import `in`.onpy.lightview.engine.models.ModelFetcher
import `in`.onpy.lightview.engine.models.ModelJobs
import `in`.onpy.lightview.engine.models.ModelRuntime
import `in`.onpy.lightview.engine.models.ModelWants
import `in`.onpy.lightview.engine.models.Models
import `in`.onpy.lightview.engine.models.PixelDecoder
import `in`.onpy.lightview.engine.smart.SmartFeatures
import `in`.onpy.lightview.engine.smart.analysis.Analysis
import `in`.onpy.lightview.engine.smart.analysis.PassCount
import `in`.onpy.lightview.engine.smart.analysis.PassId
import `in`.onpy.lightview.engine.smart.analysis.PhoneLoad
import `in`.onpy.lightview.engine.smart.analysis.Towers
import `in`.onpy.lightview.engine.smart.derived.DerivedStore
import `in`.onpy.lightview.engine.smart.people.People
import `in`.onpy.lightview.engine.smart.photosearch.PhotoSearch
import `in`.onpy.lightview.engine.system.settings.EngineSettings
import `in`.onpy.lightview.engine.system.settings.MODELS
import `in`.onpy.lightview.engine.work.Activity
import `in`.onpy.lightview.engine.work.WorkAttempts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Clock
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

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
    phoneUpright: (locator: String, longSide: Int) -> Bitmap?,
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
    online: () -> Flow<Boolean>,
    modelJobs: ModelJobs,
    private val scope: CoroutineScope,
) {
    private val models = Models(File(context.noBackupFilesDir, MODELS), catalog)

    private val wants = ModelWants(File(context.noBackupFilesDir, WANTED_MODELS))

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
            wanted = wants::all,
        )

    val downloads = ModelDownloads(features, wants, modelJobs, online, EngineLog)

    private val modelsRecovered = AtomicBoolean()

    val people =
        People(
            derivedStore,
            database,
            personChoices,
            changed = peopleChanged,
            log = EngineLog,
            models = catalog,
        )

    private val crops =
        FaceCrops(File(context.cacheDir, "faces"), files) { key, longSide ->
            database.previewQueries
                .phoneLocatorOf(key)
                .executeAsOneOrNull()
                ?.let { phoneUpright(it, longSide) }
        }

    private val towers = Towers(capable, phone)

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
            log = EngineLog,
            mode = { settings().peopleMode },
            work = backgroundThread("lightview-analysis"),
            towers = towers,
            originals = { locator, longSide ->
                phoneUpright(locator, longSide)?.let { bitmap ->
                    try {
                        bitmap.toPixels()
                    } finally {
                        bitmap.recycle()
                    }
                }
            },
        )

    val search =
        PhotoSearch(
            catalog,
            models,
            runtime,
            features,
            derivedStore,
            left = { stage.left(PassId.Image) },
            towers = towers,
            releaseImage = stage::release,
            scope = scope,
            log = EngineLog,
        )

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
        uiHidden()
        derivedStore.dropCaches()
    }

    /** Nobody searches with the app out of sight, and the image pass may be waiting for that memory. */
    fun uiHidden() {
        scope.launch { search.release() }
    }

    // A download asked for but not yet running would otherwise bring the component back.
    suspend fun remove(component: Component): Boolean =
        withContext(Dispatchers.IO) { features.remove(component).also { if (it) downloads.cancel(component) } }

    suspend fun acceptLicence(component: Component) {
        updateSettings { it.copy(licencesAccepted = it.licencesAccepted + component.id) }
    }

    val peopleOn: Boolean
        get() = features.features.value.any { it.component == Component.People && it.state == SmartFeatures.State.On }

    suspend fun faceImage(face: FaceKey): File? =
        withContext(Dispatchers.IO) { people.contentOf(face.toString())?.let { crops.crop(face, it) } }

    @OptIn(FlowPreview::class)
    internal suspend fun recover(stoppedByUser: Boolean) {
        // What models no longer offered found stays; a new pack version re-derives once downloaded.
        // Once: a start tried again must not clean up under a download the first one resumed.
        if (modelsRecovered.compareAndSet(false, true)) {
            models.cleanUp()
            features.tidy()
            scope.launch { features.leaveUnofferedMode() }
            if (stoppedByUser) downloads.stoppedByUser()
        }
        // A catalog rebuild leaves its copy of what analysis did empty.
        derivedStore.mirror()
        // Regrouping is paced so it takes a tenth of the time at most while analysis adds faces.
        val regroup = Channel<Unit>(Channel.CONFLATED)
        val lastStarted = AtomicLong(0)
        val lastTook = AtomicLong(0)

        fun notBefore() =
            lastStarted.get() +
                maxOf(
                    (if (inFront()) REGROUP_EVERY else REGROUP_AWAY).inWholeMilliseconds,
                    REGROUP_SHARE * lastTook.get(),
                )
        scope.launch { peopleChanges.debounce(CHOICES_SETTLE).collect { regroup.send(Unit) } }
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
        // The last faces a run adds wait for no deadline: the moment nothing is left, group them.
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
                    // Until it ends, the last one's duration counts, so one under way holds the deadline back.
                    lastStarted.set(started)
                    val regrouped = people.refresh()
                    lastTook.set(SystemClock.elapsedRealtime() - started)
                    if (regrouped) crops.prune(people::faceKeys)
                } catch (e: Exception) {
                    EngineLog.error("people refresh failed", e)
                }
            }
        }
    }

    private companion object {
        const val WANTED_MODELS = "model-downloads"
        val CHOICES_SETTLE = 2.seconds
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
