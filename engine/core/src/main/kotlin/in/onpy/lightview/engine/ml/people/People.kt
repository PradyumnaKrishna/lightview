// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.db.People_face
import `in`.onpy.lightview.engine.catalog.db.People_person
import `in`.onpy.lightview.engine.user.AlbumName
import `in`.onpy.lightview.engine.user.FaceKey
import `in`.onpy.lightview.engine.user.Fingerprint
import `in`.onpy.lightview.engine.user.PersonChoices

/**
 * Owns the invariant **a person is what the user said, and grouping only adds to it, never the reverse**.
 *
 * [refresh] writes the result to the catalog's mirror (`People.sq`, [Mirror]), only the rows
 * that changed; the engine runs it after analysis keeps faces and after choices about people,
 * here or synced. A change made here also writes at once the rows it decides (a person's row,
 * the faces it places or takes away), as the refresh would, so pages show it before then; the
 * refresh changes only what grouping decides. Hidden photos are grouped like any other; every
 * query that shows people leaves them out.
 *
 * Changing a group nobody named first makes it a person: every face of the group is confirmed
 * as theirs ([own]), so it outlives regrouping and new models. Where it went, and where people
 * merged went, is kept in [moves] with the mirror's rows, and a change asked under an old ID
 * lands on the person it moved to.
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
    val moves: PersonMoves = PersonMoves(),
) {
    private val q = catalog.peopleQueries

    /** What a change to a person did. */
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

    @Volatile private var last: State? = null

    @Volatile private var lastQuestions: Pair<State, List<Question>>? = null

    private var lastFaces = -1L

    /** It takes the changes' lock (`this`) only to write. */
    private val refreshing = Any()

    fun refresh(): Boolean = synchronized(refreshing) { commit(regroup()) }

    internal class Regrouped(val chosen: PersonChoices.Folded, val changesAt: Long, val grouped: Grouped?)

    internal class Grouped(
        val state: State,
        val facesAt: Long,
        val previous: FaceGroups.Grouping,
        val laps: Laps,
        val started: Long,
        val about: String,
    )

    /**
     * No grouping when neither the faces nor any choice that places them changed: only the persons' rows
     * are made again.
     */
    internal fun regroup(): Regrouped {
        val started = System.nanoTime()
        val facesAt = derived.facesChanges.value
        // Read before the fold: a change landing between them only costs [commit] a fold of its own.
        val changesAt = choices.changes
        val chosen = choices.folded()
        val before = last
        if (before != null && facesAt == lastFaces && before.chosen.places() == chosen.places()) {
            return Regrouped(chosen, changesAt, null)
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
                    profile,
                    taken = photo.taken_at,
                )
            }
        val previous = laps.lap("grouping") { derived.grouping() }
        val state = laps.lap("assign") { assign(faces, snapshot.lists, snapshot.vectors, chosen, previous, profile) }
        val about =
            "comparer ${snapshot.comparer?.value} with ${snapshot.vectors.ids.size} vectors and ${snapshot.lists.size} lists"
        return Regrouped(chosen, changesAt, Grouped(state, facesAt, previous, laps, started, about))
    }

    /**
     * A change that placed faces since the choices were read makes the result stale: nothing is written,
     * as that change asks for a refresh of its own.
     */
    @Synchronized
    internal fun commit(regrouped: Regrouped): Boolean {
        val now = if (choices.changes == regrouped.changesAt) regrouped.chosen else choices.folded()
        val grouped = regrouped.grouped
        if (grouped == null) {
            val before = last ?: return false
            if (now.places() != before.chosen.places()) return false
            val state = before.withPersons(now)
            last = state
            write(state.mirror, faces = false)
            return false
        }
        val laps = grouped.laps
        if (now.places() != grouped.state.chosen.places()) {
            timing(
                "people regrouped ${(System.nanoTime() - grouped.started) / 1_000_000}ms, a change since: not written",
            )
            return false
        }
        val state = grouped.state.withPersons(now)
        laps.lap("keep") { derived.keep(grouped.previous, state.grouping) }
        last = state
        lastFaces = grouped.facesAt
        laps.lap("write") { write(state.mirror, faces = true) }
        val mirror = state.mirror
        timing(
            "people regrouped ${(System.nanoTime() - grouped.started) / 1_000_000}ms: ${mirror.faces.size} faces, " +
                "${grouped.about}, " +
                "${mirror.faces.mapNotNullTo(HashSet()) { it.group_id }.size} groups, ${mirror.persons.size} shown, " +
                "${mirror.faces.count { it.person_id != null }} faces placed; ms: $laps",
        )
        return true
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

    class Undo internal constructor(
        internal val choices: PersonChoices.Undo,
        internal val before: Before,
        internal val moved: List<String>,
    )

    internal class Before {
        val persons = HashMap<String, People_person?>()
        val faces = HashMap<String, Pair<String?, String?>>()
    }

    /** Writes [change]'s rows in one transaction, keeping in [before] what they replace. */
    private fun patch(before: Before = Before(), change: Patch.() -> Unit): Before {
        moves.write { Writes().apply { add(before, change) }.write() }
        return before
    }

    private inner class Writes {
        private val steps = ArrayList<() -> Unit>()

        fun add(before: Before = Before(), change: Patch.() -> Unit) {
            steps += { Patch(before).change() }
        }

        fun write() {
            if (steps.isNotEmpty()) catalog.transaction { steps.forEach { it() } }
        }
    }

    /** Writes even when [change] returns early: what [own] made stays. */
    private inline fun <T> writing(change: (Writes) -> T): T {
        val writes = Writes()
        val result =
            moves.write {
                try {
                    change(writes)
                } finally {
                    writes.write()
                }
            }
        changed()
        return result
    }

    /** The next [refresh] makes them all again. */
    private inner class Patch(private val before: Before) {
        private fun keep(faces: List<People_face>) =
            faces.forEach { before.faces.putIfAbsent(it.face_key, it.person_id to it.how) }

        fun row(id: String) {
            if (id !in before.persons) before.persons[id] = q.person(id).executeAsOneOrNull()
            val person = choices.person(id)
            if (person == null) q.dropPerson(id) else q.putPerson(Mirror.row(person, last?.decisions))
        }

        fun move(from: String, to: String) {
            keep(q.facesOf(from).executeAsList())
            q.moveFaces(to, from)
        }

        fun decide(id: String, faces: Collection<FaceKey>, confirmed: Boolean) =
            faces.map { it.toString() }.chunked(CHUNK).forEach { keys ->
                keep(q.facesWithKeys(keys).executeAsList())
                if (confirmed) q.placeFaces(id, keys) else q.unplaceFaces(id, keys)
            }

        fun becomes(group: String, person: String, faces: List<FaceKey>) {
            row(person)
            decide(person, faces, confirmed = true)
            row(group)
        }

        fun restore(was: Before) {
            was.faces.forEach { (key, placed) -> q.setPlacement(placed.first, placed.second, key) }
            was.persons.forEach { (id, row) ->
                when {
                    Who.of(id) !is Who.Group -> row(id)
                    row == null -> q.dropPerson(id)
                    else -> q.putPerson(row)
                }
            }
        }
    }

    private fun done(person: String, undo: PersonChoices.Undo, before: Before, moved: List<String> = emptyList()) =
        Undoable.Done(person, Undo(undo, before, moved))

    /** Naming one face of a group names the whole group. */
    @Synchronized
    fun rename(id: String, name: AlbumName?): Undoable {
        if (Who.of(id) is Who.Group && moves.resolve(id) == id) {
            val faces = groupFaces(id) ?: return Undoable.NotFound
            val (person, undo) = choices.createUndoable(faces, name)
            val before =
                patch {
                    moves.add(id, person)
                    becomes(id, person, faces)
                }
            changed()
            return done(person, undo, before, listOf(id))
        }
        return writing { writes ->
            val person = own(id, writes) ?: return Undoable.NotFound
            val undo = choices.rename(person, name) ?: return Undoable.NotFound
            val before = Before()
            writes.add(before) { row(person) }
            done(person, undo, before)
        }
    }

    fun setHidden(id: String, hidden: Boolean): Outcome = edit(id, { choices.setHidden(it, hidden) }) { row(it) }

    fun setCover(id: String, face: FaceKey?): Outcome = edit(id, { choices.setCover(it, face) }) { row(it) }

    fun decide(id: String, faces: Collection<FaceKey>, confirmed: Boolean): Outcome =
        edit(id, { choices.decide(it, faces, confirmed) }) { decide(it, faces, confirmed) }

    /** A group becomes a person; the undo takes back the answer, not that. */
    @Synchronized
    fun answer(id: String, yes: Collection<FaceKey>, no: Collection<FaceKey>): Undoable {
        return writing { writes ->
            val person = own(id, writes) ?: return Undoable.NotFound
            val undo = choices.answer(person, yes, no) ?: return Undoable.NotFound
            val sure = yes.toSet()
            val before = Before()
            writes.add(before) {
                decide(person, sure, confirmed = true)
                decide(person, no.filter { it !in sure }, confirmed = false)
            }
            done(person, undo, before)
        }
    }

    fun removeItems(id: String, itemIds: Collection<String>): Outcome {
        val faces =
            itemIds.chunked(CHUNK).flatMap { q.facesOnItems(id, it).executeAsList() }.mapNotNull(FaceKey::parse)
        return decide(id, faces, confirmed = false)
    }

    fun contentOf(face: String): String? = q.contentOfFace(face).executeAsOneOrNull()

    /** Makes a new person of [faces], named [name]. Returns its ID. */
    @Synchronized
    fun newPerson(faces: Collection<FaceKey>, name: AlbumName?): String {
        val person = choices.create(faces, name)
        patch {
            row(person)
            decide(person, faces, confirmed = true)
        }
        changed()
        return person
    }

    /** The mirror's rows are written in one transaction, so pages see the merge whole. */
    @Synchronized
    fun merge(into: String, others: Collection<String>): Undoable {
        // Checked before anything is written, so a merge that can't be done makes no person of a group.
        val asked = others.distinct()
        if (asked.isEmpty() || into in asked || (asked + into).any { !exists(it) }) return Undoable.NotFound
        return writing { writes ->
            val creations = mutableListOf<PersonChoices.Undo>()
            val moved = mutableListOf<String>()
            val before = Before()
            val target = own(into, writes, Made(creations, moved), before) ?: return Undoable.NotFound
            val owned = asked.map { own(it, writes, Made(creations, moved), before) ?: return Undoable.NotFound }
            val undo = choices.merge(target, owned) ?: return Undoable.NotFound
            owned.forEach { moves.add(it, target) }
            moved += owned
            val refused =
                choices
                    .foldedAbout(target)
                    .newest()[target]
                    .orEmpty()
                    .filterValues { !it.confirmed }
                    .keys
            writes.add(before) {
                owned.forEach {
                    move(it, target)
                    row(it)
                }
                row(target)
                decide(target, refused, confirmed = false)
            }
            // The people made of groups go last: undone after the merge, they are gone and the groups are back.
            done(target, undo.then(creations), before, moved)
        }
    }

    @Synchronized
    fun undo(undo: Undo) {
        choices.undo(undo.choices)
        patch {
            moves.remove(undo.moved)
            restore(undo.before)
        }
        changed()
    }

    @Synchronized
    fun ignore(face: FaceKey, ignored: Boolean) {
        choices.ignore(face, ignored)
        val key = face.toString()
        moves.write {
            if (ignored) {
                q.facesWithKeys(listOf(key)).executeAsOneOrNull()?.let { unfaced[key] = it }
                q.dropFace(key)
            } else {
                unfaced.remove(key)?.let(q::putFace)
            }
        }
        changed()
    }

    private val unfaced = HashMap<String, People_face>()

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

    fun coverFaces(id: String, shown: List<String>): List<String> {
        val state = last ?: return shown
        val keys = shown.toHashSet()
        val keyOf = LinkedHashMap<Face, String>()
        Who.of(moves.resolve(id))?.let(state::facesOf)?.forEach { p ->
            val key = p.face.key.toString()
            if (key in keys) keyOf[p.face] = key
        }
        val ranked = coverOrder(keyOf.keys.toList(), state.vectors, keyOf::getValue).map(keyOf::getValue)
        val done = ranked.toHashSet()
        return ranked + shown.filter { it !in done }
    }

    private fun exists(id: String): Boolean {
        val now = moves.resolve(id)
        return when (Who.of(now)) {
            null -> false
            is Who.Group -> q.facesOf(now).executeAsList().isNotEmpty()
            is Who.Person -> choices.has(now)
        }
    }

    /** How to take back the people [own] makes of groups: their [creations], and the groups [moved]. */
    private class Made(val creations: MutableList<PersonChoices.Undo>, val moved: MutableList<String>)

    /**
     * The person [asked] is now in the user's choices, made now from its group if it is one;
     * null when neither. A person made now adds its rows to [writes], keeping what they replace
     * in [before], and how to take it back to [made], when given.
     */
    @Synchronized
    private fun own(asked: String, writes: Writes, made: Made? = null, before: Before = Before()): String? {
        val id = moves.resolve(asked)
        when (Who.of(id)) {
            null -> return null
            is Who.Person -> return id.takeIf(choices::has)
            is Who.Group -> Unit
        }
        val faces = groupFaces(id) ?: return null
        val person =
            if (made == null) {
                choices.create(faces)
            } else {
                choices.createUndoable(faces, null).let { (person, undo) -> person.also { made.creations += undo } }
            }
        moves.add(id, person)
        made?.moved?.add(id)
        writes.add(before) { becomes(id, person, faces) }
        return person
    }

    private fun groupFaces(id: String): List<FaceKey>? =
        q
            .facesOf(id)
            .executeAsList()
            .mapNotNull { FaceKey.parse(it.face_key) }
            .ifEmpty { null }

    @Synchronized
    private fun edit(id: String, change: (String) -> Boolean, write: Patch.(String) -> Unit): Outcome {
        return writing { writes ->
            val person = own(id, writes) ?: return Outcome.NotFound
            if (!change(person)) return Outcome.NotFound
            writes.add { write(person) }
            Outcome.Done(person)
        }
    }

    /** A face analysis kept: its ID in `derived.db`, key, photo, quality, and its tier and cover score under [profile]. */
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
            if (now.persons == chosen.persons) {
                this
            } else {
                val mirror = mirror.withPersons(now, decisions)
                State(now, decisions, grouping, placed, mirror, vectors, references, profile, byKey, groups, byWho)
            }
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
