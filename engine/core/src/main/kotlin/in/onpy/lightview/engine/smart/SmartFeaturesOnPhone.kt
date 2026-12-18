// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart

import app.cash.sqldelight.coroutines.asFlow
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.common.ElapsedTime
import `in`.onpy.lightview.engine.common.Logger
import `in`.onpy.lightview.engine.common.START_GRACE
import `in`.onpy.lightview.engine.data.choices.PersonChoices
import `in`.onpy.lightview.engine.data.db.FreeSpace
import `in`.onpy.lightview.engine.data.db.LocalFiles
import `in`.onpy.lightview.engine.data.db.phoneIdOf
import `in`.onpy.lightview.engine.data.identity.FaceKey
import `in`.onpy.lightview.engine.data.kept.PreviewFiles
import `in`.onpy.lightview.engine.models.Component
import `in`.onpy.lightview.engine.models.ModelDownloads
import `in`.onpy.lightview.engine.models.ModelFetcher
import `in`.onpy.lightview.engine.models.ModelJobs
import `in`.onpy.lightview.engine.models.ModelRuntime
import `in`.onpy.lightview.engine.models.ModelSource
import `in`.onpy.lightview.engine.models.ModelWants
import `in`.onpy.lightview.engine.models.Models
import `in`.onpy.lightview.engine.models.PhoneOriginals
import `in`.onpy.lightview.engine.models.PixelDecoder
import `in`.onpy.lightview.engine.smart.analysis.Analysis
import `in`.onpy.lightview.engine.smart.analysis.PassCount
import `in`.onpy.lightview.engine.smart.analysis.PassId
import `in`.onpy.lightview.engine.smart.analysis.PeopleMode
import `in`.onpy.lightview.engine.smart.analysis.PhoneLoad
import `in`.onpy.lightview.engine.smart.analysis.Towers
import `in`.onpy.lightview.engine.smart.derived.DerivedStore
import `in`.onpy.lightview.engine.smart.people.People
import `in`.onpy.lightview.engine.smart.photosearch.PhotoSearch
import `in`.onpy.lightview.engine.work.Activity
import `in`.onpy.lightview.engine.work.StageId
import `in`.onpy.lightview.engine.work.WorkAttempts
import `in`.onpy.lightview.engine.work.WorkRequests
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
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Clock
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Whether the phone has enough memory for the smart features. */
fun interface Capable {
    fun capable(): Boolean
}

/**
 * The smart features as the phone runs them: models and their downloads, analysis, People and Photo
 * search, and regrouping people as faces come.
 *
 * @param licencesAccepted the components whose model licence the user accepted on this phone.
 * @param recordLicence records the user's acceptance of a component's model licence.
 * @param elapsed for pacing regroups.
 */
class SmartFeaturesOnPhone(
    private val database: CatalogDatabase,
    private val derivedStore: DerivedStore,
    personChoices: PersonChoices,
    private val peopleChanges: Flow<Long>,
    local: LocalFiles,
    files: PreviewFiles,
    private val crops: FaceImages,
    modelSource: ModelSource,
    runtime: ModelRuntime,
    pixels: PixelDecoder,
    phoneOriginals: PhoneOriginals,
    phone: PhoneLoad,
    capable: Capable,
    freeSpace: FreeSpace,
    attempts: WorkAttempts,
    activity: Activity,
    clock: Clock,
    private val elapsed: ElapsedTime,
    licencesAccepted: () -> Set<String>,
    private val recordLicence: suspend (String) -> Unit,
    peopleMode: () -> PeopleMode,
    setPeopleMode: suspend (PeopleMode) -> Unit,
    private val work: WorkRequests,
    peopleChanged: () -> Unit,
    online: () -> Flow<Boolean>,
    modelJobs: ModelJobs,
    private val scope: CoroutineScope,
    private val log: Logger,
) : AutoCloseable {
    private val analysisThread = backgroundThread("lightview-analysis")

    private val regroupThread = backgroundThread("lightview-regroup")

    private val models = Models(local.models, modelSource.catalog)

    private val wants = ModelWants(local.modelWants)

    val features =
        SmartFeatures(
            modelSource.catalog,
            models,
            ModelFetcher(
                models,
                freeBytes = freeSpace::availableBytes,
                hosts = modelSource.hosts,
                schemes = modelSource.schemes,
            ),
            derivedStore,
            consented = { it.id in licencesAccepted() },
            changed = { work.ask(StageId.Analysis) },
            mode = peopleMode,
            commit = setPeopleMode,
            capable = capable,
            wanted = wants::all,
        )

    val downloads = ModelDownloads(features, wants, modelJobs, online, log)

    private val modelsRecovered = AtomicBoolean()

    val people =
        People(
            derivedStore,
            database,
            personChoices,
            changed = peopleChanged,
            log = log,
            models = modelSource.catalog,
        )

    private val towers = Towers(capable, phone)

    internal val stage =
        Analysis(
            database,
            derivedStore,
            modelSource.catalog,
            models,
            runtime,
            pixels,
            files,
            attempts,
            activity,
            clock,
            unloadable = features::unloadable,
            phone = phone,
            log = log,
            mode = peopleMode,
            work = analysisThread,
            towers = towers,
            originals = phoneOriginals,
        )

    val search =
        PhotoSearch(
            modelSource.catalog,
            models,
            runtime,
            features,
            derivedStore,
            left = { stage.left(PassId.Image) },
            towers = towers,
            releaseImage = stage::release,
            scope = scope,
            log = log,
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
        recordLicence(component.id)
    }

    val peopleOn: Boolean
        get() = features.features.value.any { it.component == Component.People && it.state == SmartFeatures.State.On }

    suspend fun faceImage(face: FaceKey): File? =
        withContext(Dispatchers.IO) {
            people.contentOf(face.toString())?.let { content ->
                crops.cached(face, content) ?: crops.crop(face, content, database.previewQueries.phoneIdOf(content))
            }
        }

    /** Closes the models loaded and the threads analysis and regrouping run on; the scope is its owner's. */
    override fun close() {
        stage.release()
        runBlocking { search.release() }
        analysisThread.close()
        regroupThread.close()
    }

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
                    (if (work.inFront) REGROUP_EVERY else REGROUP_AWAY).inWholeMilliseconds,
                    REGROUP_SHARE * lastTook.get(),
                )
        scope.launch { peopleChanges.debounce(CHOICES_SETTLE).collect { regroup.send(Unit) } }
        scope.launch { stage.saved.collect { features.refresh() } }

        fun regroupAfter(changes: Flow<*>) =
            scope.launch {
                changes.drop(1).conflate().collect {
                    // Re-read the deadline: a regroup under way moves it, and so does the app coming back.
                    while (true) {
                        val wait = notBefore() - elapsed.millis()
                        if (wait <= 0) break
                        delay(minOf(wait, REGROUP_EVERY.inWholeMilliseconds))
                    }
                    // Counted from the ask: changes landing before the regroup starts would find the old start.
                    lastStarted.set(elapsed.millis())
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
        scope.launch(regroupThread) {
            delay(START_GRACE)
            for (ask in regroup) {
                try {
                    val started = elapsed.millis()
                    // Until it ends, the last one's duration counts, so one under way holds the deadline back.
                    lastStarted.set(started)
                    val regrouped = people.refresh()
                    lastTook.set(elapsed.millis() - started)
                    if (regrouped) crops.prune(people.faceKeys())
                } catch (e: Exception) {
                    log.error("people refresh failed", e)
                }
            }
        }
    }

    private companion object {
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

/** Faces cut from their photos, kept as files the app shows. */
interface FaceImages {
    /** The crop already made from the kept preview, or from the phone's photo when none is kept. */
    fun cached(face: FaceKey, contentKey: String): File?

    /**
     * Cut from the kept preview, or from the phone's own photo [phoneId] when there is none.
     * Null when the photo is neither kept nor readable on the phone.
     */
    fun crop(face: FaceKey, contentKey: String, phoneId: Long?): File?

    /** Keeps the newest crop of each face among [faces] and drops the rest. */
    fun prune(faces: Collection<String>)
}
