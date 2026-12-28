// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.people

import app.cash.sqldelight.coroutines.asFlow
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.common.Logger
import `in`.onpy.lightview.engine.data.choices.PersonChoices
import `in`.onpy.lightview.engine.data.db.phoneIdOf
import `in`.onpy.lightview.engine.data.identity.FaceKey
import `in`.onpy.lightview.engine.smart.FaceImages
import `in`.onpy.lightview.engine.smart.analysis.Analysis
import `in`.onpy.lightview.engine.smart.analysis.AnalysisPlans
import `in`.onpy.lightview.engine.smart.analysis.FaceProfile
import `in`.onpy.lightview.engine.smart.analysis.FaceQuality
import `in`.onpy.lightview.engine.smart.derived.DerivedStore
import `in`.onpy.lightview.engine.work.START_GRACE
import `in`.onpy.lightview.engine.work.WorkRequests
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import `in`.onpy.lightview.engine.catalog.db.Person as PersonRow

/**
 * Owns the invariant **a person is what the user said, and grouping only adds to it, never the reverse**.
 * A face without the active comparer's vector yet is confirmable, but never grouped, voted for or a reference.
 */
class People internal constructor(
    private val store: DerivedStore,
    private val catalog: CatalogDatabase,
    private val choices: PersonChoices,
    plans: AnalysisPlans,
    private val crops: FaceImages,
    changed: () -> Unit = {},
    private val log: Logger = Logger.None,
) {
    val moves = PersonMoves()
    internal val regrouping = PeopleRefresh(store, catalog, choices, plans, log)
    val commands = PersonCommands(PersonWrites(catalog, choices, moves, regrouping, changed), choices, moves, catalog)
    private val pacing = AtomicBoolean()

    @Volatile private var live: StateFlow<PeopleShown?>? = null

    sealed interface Outcome {
        data class Done(val id: String) : Outcome

        data object NotFound : Outcome
    }

    sealed interface Undoable {
        data class Done(val id: String, val undo: Undo) : Undoable

        data object NotFound : Undoable
    }

    data class Suggestion(
        val group: String,
        val faces: List<FaceKey>,
        val score: Float,
        val person: Boolean = false,
        val places: Int = faces.size,
    )

    data class Question(val person: String, val suggestion: Suggestion)

    class Undo internal constructor(
        internal val choices: PersonChoices.Undo,
        internal val before: Before,
        internal val moved: List<String>,
    )

    internal class Before {
        val persons = HashMap<String, PersonRow?>()
        val faces = HashMap<String, Pair<String?, String?>>()
    }

    private val regroup = Channel<Unit>(Channel.CONFLATED)

    fun suggestions(id: String): List<Suggestion> = regrouping.state?.suggest(id).orEmpty()

    fun questions(): List<Question> = regrouping.questions

    fun candidates(face: FaceKey): List<String> = regrouping.state?.candidates(face).orEmpty()

    /** The keys among [shown] to suggest as the cover of [id], best first. */
    fun coverFaces(id: String, shown: Collection<String>): List<String> {
        val state = regrouping.state ?: return shown.take(1)
        val who = Who.of(moves.resolve(id)) ?: return emptyList()
        val keys = shown.toHashSet()
        return Covers(state, store.looks.all()).suggested(who) { it.key.toString() in keys }.map { it.key.toString() }
    }

    /** Read together so people and their moves agree. Shared while the engine is running. */
    fun shown(every: Duration = 1.seconds): Flow<PeopleShown> {
        // The app opened: covers left to look at while it was away are looked at now.
        regroup.trySend(Unit)
        return if (every == 1.seconds) live?.filterNotNull() ?: shownFlow(every) else shownFlow(every)
    }

    private fun shownFlow(every: Duration): Flow<PeopleShown> =
        flow {
            merge(
                catalog.peopleQueries.changes().asFlow(),
                regrouping.refreshes.drop(1),
            ).conflate().collect {
                val seenMoves = moves.changes.value
                val seenRefreshes = regrouping.refreshes.value
                emit(
                    moves.read { moved, changes ->
                        PeopleShown(catalog.peopleNow(), moved, changes, regrouping.questions.size)
                    },
                )
                withTimeoutOrNull(every) {
                    merge(
                        moves.changes.filter { it != seenMoves },
                        regrouping.refreshes.filter { it != seenRefreshes },
                    ).first()
                }
            }
        }

    /** Blocks; may write a crop file. Null when the face has no row, or its photo is neither kept nor on the phone. */
    fun faceImage(face: FaceKey): File? =
        catalog.peopleQueries.contentOfFace(face.toString()).executeAsOneOrNull()?.let { content ->
            crops.cached(face, content) ?: crops.crop(face, content, catalog.previewQueries.phoneIdOf(content))
        }

    /** Regroups as faces and choices change, paced to a tenth of the time at most while analysis adds faces. Once. */
    @OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
    internal fun start(
        work: WorkRequests,
        time: TimeSource.WithComparableMarks,
        saved: Flow<Analysis.Saved>,
        covers: CoverLooks,
        scope: CoroutineScope,
        on: CoroutineContext,
    ) {
        if (!pacing.compareAndSet(false, true)) return
        live = shownFlow(1.seconds).stateIn(scope, SharingStarted.Lazily, null)
        val lastStarted = AtomicReference<ComparableTimeMark?>()
        val lastTook = AtomicReference(Duration.ZERO)

        fun notBefore() =
            lastStarted.get()?.plus(
                maxOf(if (work.inFront) REGROUP_EVERY else REGROUP_AWAY, lastTook.get() * REGROUP_SHARE),
            )
        scope.launch { choices.changeCount.debounce(CHOICES_SETTLE).collect { regroup.send(Unit) } }

        fun regroupAfter(changes: Flow<*>) =
            scope.launch {
                changes.drop(1).conflate().collect {
                    // Re-read the deadline: a regroup under way moves it, and so does the app coming back.
                    while (true) {
                        val wait = (notBefore() ?: break) - time.markNow()
                        if (!wait.isPositive()) break
                        delay(minOf(wait, REGROUP_EVERY))
                    }
                    // Counted from the ask: changes landing before the regroup starts would find the old start.
                    lastStarted.set(time.markNow())
                    regroup.send(Unit)
                }
            }
        regroupAfter(store.facesChanges)
        // A rebuilt or restored catalog comes back item by item after start, and its people with it.
        regroupAfter(catalog.assetQueries.contentCount().asFlow())
        // The last faces a run adds wait for no deadline: the moment nothing is left, group them.
        scope.launch {
            saved
                .filter { it.settled && it.batches > 0 }
                .distinctUntilChanged()
                .collect { regroup.send(Unit) }
        }
        scope.launch(on) {
            delay(START_GRACE)
            regroup.consumeEach {
                try {
                    val started = time.markNow()
                    // Until it ends, the last one's duration counts, so one under way holds the deadline back.
                    lastStarted.set(started)
                    val regrouped = regrouping.refresh()
                    lastTook.set(started.elapsedNow())
                    if (regrouped) {
                        precutCovers(crops, catalog, log)
                        crops.prune(regrouping.faceKeys())
                    }
                    // While the app is open and nothing else is asked: one short round at a time.
                    while (work.inFront && regroup.isEmpty && regrouping.lookCloser(covers) { regroup.isEmpty }) {
                        precutCovers(crops, catalog, log)
                    }
                } catch (e: Exception) {
                    log.error("people refresh failed", e)
                }
            }
        }
    }

    internal class Face(
        val id: Long,
        val key: FaceKey,
        val content: String,
        val quality: FaceQuality,
        profile: FaceProfile,
        /** When its photo was taken, in milliseconds as `asset.local_date_time`; 0 when unknown. */
        val taken: Long = 0,
    ) {
        val tier: FaceQuality.Tier = quality.tier(profile)
        val cover: Double = quality.cover(profile)

        /** Its tier first, then the detector's score. */
        val clarity: Double =
            quality.score.toDouble() -
                when (tier) {
                    FaceQuality.Tier.Good -> 0.0
                    FaceQuality.Tier.Fair -> 1.0
                    FaceQuality.Tier.Poor -> 2.0
                }
    }

    internal class State(
        val chosen: PersonChoices.Folded,
        val decisions: Decisions,
        val grouping: FaceGroups.Grouping,
        val placed: List<Placed>,
        val mirror: Mirror,
        val vectors: FaceGraph.Vectors,
        val references: Map<Who, IntArray>,
        val profile: FaceProfile,
        val byKey: Map<FaceKey, Placed> = placed.associateBy { it.face.key },
        val groups: Map<Long, List<Placed>> = placed.filter { it.group != null }.groupBy { it.group!! },
        private val byWho: Map<Who, List<Placed>> = placed.filter { it.who != null }.groupBy { it.who!! },
    ) {
        val hidden: Set<String> =
            chosen.persons.values
                .filter { it.hidden }
                .mapTo(HashSet()) { it.id }

        fun facesOf(who: Who): List<Placed> = byWho[who].orEmpty()

        fun rejected(who: Who): Set<Long> = (who as? Who.Person)?.let { decisions.rejectedFor[it.id] }.orEmpty()

        fun withPersons(now: PersonChoices.Folded): State =
            if (now.persons == chosen.persons) this else with(now, mirror.withPersons(now, decisions))

        fun withCovers(covers: Set<String>): State = with(chosen, mirror.withCovers(covers))

        private fun with(chosen: PersonChoices.Folded, mirror: Mirror) =
            State(chosen, decisions, grouping, placed, mirror, vectors, references, profile, byKey, groups, byWho)
    }

    internal companion object {
        private val CHOICES_SETTLE = 2.seconds
        private val REGROUP_EVERY = 1.minutes
        private val REGROUP_AWAY = 5.minutes
        private const val REGROUP_SHARE = 10

        fun assign(
            all: List<Face>,
            lists: Map<Long, FaceGraph.Near>,
            vectors: FaceGraph.Vectors,
            chosen: PersonChoices.Folded,
            previous: FaceGroups.Grouping,
            profile: FaceProfile,
        ): State {
            val decisions = Decisions.of(all, chosen)
            val grouping =
                FaceGroups.group(
                    decisions.faces.filter { vectors.has(it.id) }.map {
                        FaceGroups.Face(
                            it.id,
                            it.content,
                            it.tier,
                            decisions.confirmed[it.id],
                            decisions.rejected[it.id].orEmpty(),
                        )
                    },
                    lists,
                    vectors,
                    profile,
                    previous,
                )
            val whose = persons(decisions, grouping, lists, profile)
            val placed =
                decisions.faces.map { f ->
                    val w = whose[f.id]
                    Placed(f, w?.first, w?.second, grouping.placed[f.id])
                }
            return State(
                chosen,
                decisions,
                grouping,
                placed,
                Mirror.of(placed, chosen, decisions),
                vectors,
                references(placed, vectors),
                profile,
            )
        }
    }
}

private const val PRECUT_COVERS = 32

/** Cuts missing cover crops for the top visible people after commit so People opens warm. */
private fun precutCovers(crops: FaceImages, catalog: CatalogDatabase, log: Logger) {
    val covers =
        try {
            catalog.peopleNow().take(PRECUT_COVERS).mapNotNull { FaceKey.parse(it.cover.key) }
        } catch (e: Exception) {
            log.error("people cover precut query failed", e)
            return
        }
    for (key in covers) {
        try {
            val content = catalog.peopleQueries.contentOfFace(key.toString()).executeAsOneOrNull() ?: continue
            if (crops.cached(key, content) == null) {
                crops.crop(key, content, catalog.previewQueries.phoneIdOf(content))
            }
        } catch (e: Exception) {
            log.error("people cover precut failed for $key", e)
        }
    }
}
