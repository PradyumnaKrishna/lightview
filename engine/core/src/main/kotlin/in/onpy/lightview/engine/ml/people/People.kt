// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.user.AlbumName
import `in`.onpy.lightview.engine.user.FaceKey
import `in`.onpy.lightview.engine.user.Fingerprint
import `in`.onpy.lightview.engine.user.PersonChoices

/**
 * Owns the invariant **a person is what the user said, and grouping only adds to it, never the reverse**.
 *
 * [refresh] writes the result to the catalog's mirror (`People.sq`, [Mirror]), only the rows
 * that changed; the engine runs it after analysis keeps faces and after any choice about people,
 * here or synced. Hidden photos are grouped like any other; every query that shows people
 * leaves them out.
 *
 * Changing a group nobody named first makes it a person: every face of the group is confirmed
 * as theirs ([own]), so it outlives regrouping and new models.
 *
 * People groups with one comparer, the store's active one, under its [FaceProfile]. A face
 * without that comparer's vector yet (found since it switched) is **unplaced**: in the mirror
 * and confirmable, its person's when confirmed, but never grouped, voted for or a reference.
 *
 * @param changed told after each change the user made here, so it syncs.
 * @param timing told one line per refresh, for the log: how long it took, step by step, and what it made.
 * @param models where the active comparer, and so the [FaceProfile] People groups with, comes from.
 */
class People(
    private val derived: DerivedStore,
    private val catalog: CatalogDatabase,
    private val choices: PersonChoices,
    private val changed: () -> Unit = {},
    private val timing: (String) -> Unit = {},
    private val models: ModelCatalog = ModelCatalog.RELEASE,
) {
    private val q = catalog.peopleQueries

    /** What a change to a person did. */
    sealed interface Outcome {
        data class Done(val id: String) : Outcome

        data object NotFound : Outcome
    }

    /** What [merge] or [answer] did: [Done] with what [undo] takes back. */
    sealed interface Undoable {
        data class Done(val id: String, val undo: PersonChoices.Undo) : Undoable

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

    @Volatile private var last: State? = null

    @Volatile private var lastQuestions: Pair<State, List<Question>>? = null

    private var lastFaces = -1L

    /**
     * Makes the mirror again from the faces kept now and the user's choices. When neither the
     * faces nor any choice that places them changed since the last refresh (only names, hidden
     * people or covers did), only the persons' rows are made again, with no regrouping.
     */
    @Synchronized
    fun refresh() {
        val started = System.nanoTime()
        val facesAt = derived.facesChanges.value
        val chosen = choices.folded()
        val before = last
        if (before != null && facesAt == lastFaces && before.chosen.places() == chosen.places()) {
            val state = before.withPersons(chosen)
            last = state
            write(state.mirror)
            timing("people persons only ${(System.nanoTime() - started) / 1_000_000}ms")
            return
        }
        val laps = Laps()
        val content = laps.lap("content") { q.faceContent().executeAsList().associateBy { it.content_key } }
        val snapshot = derived.faces(laps)
        val profile = profileOf(snapshot.comparer)
        val faces =
            snapshot.rows.mapNotNull { row ->
                val photo = content[row.contentKey] ?: return@mapNotNull null
                val box = row.box ?: return@mapNotNull null
                Face(
                    row.id,
                    FaceKey(Fingerprint(photo.fingerprint), box),
                    row.contentKey,
                    row.quality,
                    row.quality.tier(profile),
                    taken = photo.taken_at,
                )
            }
        val previous = laps.lap("grouping") { derived.grouping() }
        val state = laps.lap("assign") { assign(faces, snapshot.lists, snapshot.vectors, chosen, previous, profile) }
        laps.lap("keep") { derived.keep(previous, state.grouping) }
        last = state
        lastFaces = facesAt
        laps.lap("write") { write(state.mirror) }
        // The groups made persons are in the mirror as those persons now.
        made.clear()
        val mirror = state.mirror
        timing(
            "people regrouped ${(System.nanoTime() - started) / 1_000_000}ms: ${mirror.faces.size} faces, " +
                "comparer ${snapshot.comparer?.value} with ${snapshot.vectors.ids.size} vectors " +
                "and ${snapshot.lists.size} lists, " +
                "${mirror.faces.mapNotNullTo(HashSet()) { it.group_id }.size} groups, ${mirror.persons.size} shown, " +
                "${mirror.faces.count { it.person_id != null }} faces placed; ms: $laps",
        )
    }

    fun faceKeys(): List<String> =
        last
            ?.mirror
            ?.faces
            ?.map { it.face_key }
            .orEmpty()

    /** A comparer no pack knows is a bug. */
    private fun profileOf(comparer: ModelKey?): FaceProfile =
        if (comparer == null) {
            checkNotNull(models.plan(Component.People, PeopleMode.Standard).comparer?.profile)
        } else {
            models.profileOf(comparer) ?: error("No pack knows comparer ${comparer.value}")
        }

    /** Writes [mirror] over the catalog's, only the rows that changed: every page watching people loads again on a write. */
    private fun write(mirror: Mirror) {
        val persons = q.persons().executeAsList().associateBy { it.id }
        val faces = q.allFaces().executeAsList().associateBy { it.face_key }
        val newPersons = mirror.persons.associateBy { it.id }
        val newFaces = mirror.faces.associateBy { it.face_key }
        if (persons == newPersons && faces == newFaces) return
        catalog.transaction {
            persons.keys.filter { it !in newPersons }.forEach(q::dropPerson)
            faces.keys.filter { it !in newFaces }.forEach(q::dropFace)
            newPersons.values.filter { persons[it.id] != it }.forEach(q::putPerson)
            newFaces.values.filter { faces[it.face_key] != it }.forEach(q::putFace)
        }
    }

    /** Naming one face of a group names the whole group. */
    @Synchronized
    fun rename(id: String, name: AlbumName?): Undoable {
        if (Who.of(id) is Who.Group && id !in made) {
            val faces = groupFaces(id) ?: return Undoable.NotFound
            val (person, undo) = choices.createUndoable(faces, name)
            made[id] = person
            changed()
            return Undoable.Done(person, undo)
        }
        val person = own(id) ?: return Undoable.NotFound
        val undo = choices.rename(person, name) ?: return Undoable.NotFound
        changed()
        return Undoable.Done(person, undo)
    }

    /** Hides [id] from People and Search, or shows them again. */
    fun setHidden(id: String, hidden: Boolean): Outcome = edit(id) { choices.setHidden(it, hidden) }

    /** Makes [face] the cover of [id]; null leaves it to People. */
    fun setCover(id: String, face: FaceKey?): Outcome = edit(id) { choices.setCover(it, face) }

    fun decide(id: String, faces: Collection<FaceKey>, confirmed: Boolean): Outcome =
        edit(id) { choices.decide(it, faces, confirmed) }

    /**
     * The user's answer about [id] (a review: a group accepted, refused, or accepted but for
     * some faces): faces [yes] are theirs, [no] are not. [id] may be a group, which becomes a person.
     */
    @Synchronized
    fun answer(id: String, yes: Collection<FaceKey>, no: Collection<FaceKey>): Undoable {
        val person = own(id) ?: return Undoable.NotFound
        val undo = choices.answer(person, yes, no) ?: return Undoable.NotFound
        changed()
        return Undoable.Done(person, undo)
    }

    fun removeItems(id: String, itemIds: Collection<String>): Outcome {
        val faces =
            itemIds.chunked(CHUNK).flatMap { q.facesOnItems(id, it).executeAsList() }.mapNotNull(FaceKey::parse)
        return decide(id, faces, confirmed = false)
    }

    fun contentOf(face: String): String? = q.contentOfFace(face).executeAsOneOrNull()

    /** Makes a new person of [faces], named [name]. Returns its ID. */
    fun newPerson(faces: Collection<FaceKey>, name: AlbumName?): String = choices.create(faces, name).also { changed() }

    /**
     * Merges [others] into [into] ([PersonChoices.merge]); groups among them become persons first.
     */
    @Synchronized
    fun merge(into: String, others: Collection<String>): Undoable {
        // Checked before anything is written, so a merge that can't be done makes no person of a group.
        val asked = others.distinct()
        if (asked.isEmpty() || into in asked || (asked + into).any { !exists(it) }) return Undoable.NotFound
        val creations = mutableListOf<PersonChoices.Undo>()
        val target = own(into, creations) ?: return Undoable.NotFound
        val owned = asked.map { own(it, creations) ?: return Undoable.NotFound }
        val undo = choices.merge(target, owned) ?: return Undoable.NotFound
        changed()
        // The people made of groups go last: undone after the merge, they are gone and the groups are back.
        return Undoable.Done(target, undo.then(creations))
    }

    @Synchronized
    fun undo(undo: PersonChoices.Undo) {
        choices.undo(undo)
        made.values.removeAll { !choices.has(it) }
        changed()
    }

    /** Says [face] is not a face ([ignored]), or takes that back. */
    fun ignore(face: FaceKey, ignored: Boolean) {
        choices.ignore(face, ignored)
        changed()
    }

    /** What may be [id] (a person or a group), most alike first ([suggest]); empty before the first [refresh]. */
    fun suggestions(id: String): List<Suggestion> = last?.let { it.suggest(id, it.profile) }.orEmpty()

    fun questions(): List<Question> {
        val state = last ?: return emptyList()
        lastQuestions?.takeIf { it.first === state }?.let { return it.second }
        return state.questions(state.profile).also { lastQuestions = state to it }
    }

    /** How many [questions] there are, for the Review all button. */
    fun questionCount(): Int = questions().size

    fun candidates(face: FaceKey): List<String> = last?.candidates(face).orEmpty()

    /** Groups made persons since the mirror was last made, so a second edit before then finds the same person. */
    private val made = HashMap<String, String>()

    private fun exists(id: String): Boolean =
        when (Who.of(id)) {
            null -> false
            is Who.Group -> id in made || q.facesOf(id).executeAsList().isNotEmpty()
            is Who.Person -> choices.has(id)
        }

    /**
     * The person [id] is in the user's choices, made now from its group if it is one; null when
     * neither. A person made now adds how to take it back to [creations], when given.
     */
    @Synchronized
    private fun own(id: String, creations: MutableList<PersonChoices.Undo>? = null): String? {
        when (Who.of(id)) {
            null -> return null
            is Who.Person -> return id.takeIf(choices::has)
            is Who.Group -> Unit
        }
        made[id]?.let { return it }
        val faces = groupFaces(id) ?: return null
        if (creations == null) return choices.create(faces).also { made[id] = it }
        val (person, undo) = choices.createUndoable(faces, null)
        creations += undo
        made[id] = person
        return person
    }

    private fun groupFaces(id: String): List<FaceKey>? =
        q
            .facesOf(id)
            .executeAsList()
            .mapNotNull { FaceKey.parse(it.face_key) }
            .ifEmpty { null }

    @Synchronized
    private fun edit(id: String, change: (String) -> Boolean): Outcome {
        val person = own(id) ?: return Outcome.NotFound
        if (!change(person)) return Outcome.NotFound
        changed()
        return Outcome.Done(person)
    }

    /** A face analysis kept: its ID in `derived.db`, key, photo, quality and its tier under the profile. */
    internal class Face(
        val id: Long,
        val key: FaceKey,
        val content: String,
        val quality: FaceQuality,
        val tier: FaceQuality.Tier,
        /** When its photo was taken, in milliseconds as `asset.local_date_time`; 0 when unknown. */
        val taken: Long = 0,
    ) {
        /** How clear it is, for covers and order: its tier first, then the detector's score. */
        val clarity: Double =
            quality.score.toDouble() -
                when (tier) {
                    FaceQuality.Tier.Good -> 0.0
                    FaceQuality.Tier.Fair -> 1.0
                    FaceQuality.Tier.Poor -> 2.0
                }
    }

    /**
     * A refresh's result: the [chosen] choices and their [decisions], the faces' [grouping], every
     * face placed, the mirror made from them, and what suggestions and the picker read: the faces' [vectors],
     * each person's and group's [references] (indices into [vectors]), the [hidden] persons and
     * the comparer's [profile].
     */
    internal class State(
        val chosen: PersonChoices.Folded,
        val decisions: Decisions,
        val grouping: FaceGroups.Grouping,
        val placed: List<Placed>,
        val mirror: Mirror,
        val vectors: FaceGraph.Vectors,
        val references: Map<Who, IntArray>,
        val profile: FaceProfile,
    ) {
        val hidden: Set<String> =
            chosen.persons.values
                .filter { it.hidden }
                .mapTo(HashSet()) { it.id }
        val byKey: Map<FaceKey, Placed> = placed.associateBy { it.face.key }
        val groups: Map<Long, List<Placed>> = placed.filter { it.group != null }.groupBy { it.group!! }
        private val byWho: Map<Who, List<Placed>> = placed.filter { it.who != null }.groupBy { it.who!! }

        fun facesOf(who: Who): List<Placed> = byWho[who].orEmpty()

        fun rejected(who: Who): Set<Long> = (who as? Who.Person)?.let { decisions.rejectedFor[it.id] }.orEmpty()

        /** This placement under [now], whose choices place every face as [chosen] did: only names, hidden people and covers differ. */
        fun withPersons(now: PersonChoices.Folded) =
            State(now, decisions, grouping, placed, Mirror.of(placed, now, decisions), vectors, references, profile)
    }

    private fun PersonChoices.Folded.places() = listOf(persons.keys, faces, merged, ignored)

    internal companion object {
        /** Keys per `IN` list, well under SQLite's variable limit. */
        const val CHUNK = 500

        /**
         * The class's steps, as a pure function of the faces, their neighbour [lists] and [vectors],
         * the user's choices, and the [previous] grouping (for group IDs). [profile] is the comparer's, as the faces' tiers are. Faces [vectors] lacks are
         * unplaced (see the class).
         */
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
