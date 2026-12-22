// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.people

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.common.Logger
import `in`.onpy.lightview.engine.data.choices.PersonChoices
import `in`.onpy.lightview.engine.data.identity.FaceKey
import `in`.onpy.lightview.engine.data.identity.Fingerprint
import `in`.onpy.lightview.engine.models.Component
import `in`.onpy.lightview.engine.models.ModelKey
import `in`.onpy.lightview.engine.smart.analysis.AnalysisPlans
import `in`.onpy.lightview.engine.smart.analysis.FaceProfile
import `in`.onpy.lightview.engine.smart.analysis.PeopleMode
import `in`.onpy.lightview.engine.smart.derived.DerivedStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Its monitor is People's changes' lock: [commit] and every person command write under it. */
internal class PeopleRefresh(
    private val store: DerivedStore,
    private val catalog: CatalogDatabase,
    private val choices: PersonChoices,
    private val plans: AnalysisPlans,
    private val log: Logger,
) {
    private val q = catalog.peopleQueries

    internal class Snapshot(val state: People.State, val questions: List<People.Question>)

    @Volatile private var current: Snapshot? = null

    val state: People.State? get() = current?.state

    val questions: List<People.Question> get() = current?.questions.orEmpty()

    private val refreshed = MutableStateFlow(0L)
    val refreshes: StateFlow<Long> = refreshed.asStateFlow()

    private var lastFaces = -1L

    /** [refresh] holds it while it regroups, and takes the changes' lock (`this`) only to [commit]. */
    private val refreshing = Any()

    fun refresh(): Boolean = synchronized(refreshing) { commit(regroup()) }

    class Regrouped(
        val chosen: PersonChoices.Folded,
        val changesAt: Long,
        val grouped: Grouped?,
        val updated: Snapshot? = null,
    )

    class Grouped(
        val state: People.State,
        val questions: List<People.Question>,
        val facesAt: Long,
        val previous: FaceGroups.Grouping,
        val started: Long,
        val about: String,
    )

    /**
     * No grouping when neither the faces nor any choice that places them changed: only the persons' rows
     * are made again.
     */
    fun regroup(): Regrouped {
        val started = System.nanoTime()
        val facesAt = store.facesChanges.value
        // Read before the fold: a change landing between them only costs [commit] a fold of its own.
        val changesAt = choices.changes
        val chosen = choices.folded()
        val before = current
        if (before != null && facesAt == lastFaces && before.state.chosen.places() == chosen.places()) {
            val updated = before.state.withPersons(chosen)
            val updatedSnapshot =
                if (updated === before.state) before else Snapshot(updated, updated.questions())
            return Regrouped(chosen, changesAt, null, updatedSnapshot)
        }
        val content = q.faceContent().executeAsList().associateBy { it.content_key }
        val snapshot = store.faces()
        val profile = profileOf(snapshot.comparer)
        val faces =
            snapshot.rows.mapNotNull { row ->
                val photo = content[row.contentKey] ?: return@mapNotNull null
                val box = row.box ?: return@mapNotNull null
                People.Face(
                    row.id,
                    FaceKey(Fingerprint(photo.fingerprint), box),
                    row.contentKey,
                    row.quality,
                    profile,
                    taken = photo.taken_at,
                )
            }
        val previous = store.grouping()
        val state = People.assign(faces, snapshot.lists, snapshot.vectors, chosen, previous, profile)
        // Computed here on the regroup thread so opening People or Review never stalls on it.
        val questions = state.questions()
        val about =
            "comparer ${snapshot.comparer?.value} with ${snapshot.vectors.ids.size} vectors and ${snapshot.lists.size} lists"
        return Regrouped(chosen, changesAt, Grouped(state, questions, facesAt, previous, started, about))
    }

    /**
     * A change that placed faces since the choices were read makes the result stale: nothing is written,
     * as that change asks for a refresh of its own.
     */
    @Synchronized
    fun commit(regrouped: Regrouped): Boolean {
        val now = if (choices.changes == regrouped.changesAt) regrouped.chosen else choices.folded()
        val grouped = regrouped.grouped
        if (grouped == null) {
            val before = current ?: return false
            if (now.places() != before.state.chosen.places()) return false
            val next =
                if (now.persons == regrouped.chosen.persons && regrouped.updated != null) {
                    regrouped.updated
                } else {
                    val state = before.state.withPersons(now)
                    if (state === before.state) before else Snapshot(state, before.questions)
                }
            current = next
            write(next.state.mirror, faces = false)
            refreshed.value++
            return false
        }
        if (now.places() != grouped.state.chosen.places()) {
            log.debug(
                "people: regrouped ${(System.nanoTime() - grouped.started) / 1_000_000} ms, a change since: not written",
            )
            return false
        }
        val state = grouped.state.withPersons(now)
        store.keep(grouped.previous, state.grouping)
        current = Snapshot(state, grouped.questions)
        lastFaces = grouped.facesAt
        write(state.mirror, faces = true)
        refreshed.value++
        val mirror = state.mirror
        log.debug(
            "people: regrouped ${(System.nanoTime() - grouped.started) / 1_000_000} ms: ${mirror.faces.size} faces, " +
                "${grouped.about}, " +
                "${mirror.faces.mapNotNullTo(HashSet()) { it.group_id }.size} groups, ${mirror.persons.size} shown, " +
                "${mirror.faces.count { it.person_id != null }} faces placed",
        )
        return true
    }

    fun faceKeys(): List<String> =
        state
            ?.mirror
            ?.faces
            ?.map { it.face_key }
            .orEmpty()

    /** A comparer no pack knows is a bug. */
    private fun profileOf(comparer: ModelKey?): FaceProfile =
        if (comparer == null) {
            checkNotNull(plans.plan(Component.People, PeopleMode.Standard).comparer?.let { plans.profileOf(it.key) })
        } else {
            plans.profileOf(comparer) ?: error("No pack knows comparer ${comparer.value}")
        }

    /** Every page watching people loads again on a write. */
    private fun write(mirror: Mirror, faces: Boolean) {
        val persons = q.persons().executeAsList().associateBy { it.id }
        val newPersons = mirror.persons.associateBy { it.id }
        val old = if (faces) q.allFaces().executeAsList().associateBy { it.face_key } else emptyMap()
        val new = if (faces) mirror.faces.associateBy { it.face_key } else emptyMap()
        if (persons == newPersons && old == new) return
        catalog.transaction {
            persons.keys.filter { it !in newPersons }.forEach(q::dropPerson)
            old.keys.filter { it !in new }.forEach(q::dropFace)
            newPersons.values.filter { persons[it.id] != it }.forEach(q::putPerson)
            new.values.filter { old[it.face_key] != it }.forEach(q::putFace)
        }
    }

    private fun PersonChoices.Folded.places() = listOf(persons.keys, faces, merged, ignored)
}
