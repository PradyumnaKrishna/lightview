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
 * Who is in which photo. Owns the invariant **a
 * person is what the user said, and grouping only adds to it, never the reverse**:
 *
 * 1. Faces are the ones analysis kept, one per face key (copies of a photo share theirs),
 *    without the boxes the user said are not a face.
 * 2. The user's confirmed and rejected faces ([PersonChoices]) are matched again to the faces
 *    found now, on the same photo, by box overlap (IoU at least [MATCH]); a choice that matches
 *    nothing waits. A merged person's choices count for the person it went to.
 * 3. [FaceGroups] groups the faces, never joining faces confirmed for two people, or a face
 *    confirmed for someone with one rejected for them.
 * 4. A group holding faces confirmed for one person is theirs; one holding several people's is
 *    split along them, each other face going to the person whose confirmed faces there it is
 *    clearly nearest ([LEAD]), else to no one. A group with none is a group nobody named yet,
 *    [GROUP] and its ID, shown once it has faces from two photos.
 * 5. A face no person's group holds, but whose nearest faces are mostly one person's, joins
 *    them by vote ([Vote]): a gap is better than a wrong name.
 *
 * In 4 and 5, a face is never given to someone when a face rejected for them is nearer to it
 * than the faces it would join them by: every "not them" keeps faces like it away.
 * 6. A confirmed face is its person's whatever grouping says; a rejected face never is; and a
 *    person has at most one face per photo unless the user confirmed more.
 *
 * [refresh] writes the result to the catalog's mirror (`People.sq`), only the rows that
 * changed; the engine runs it after analysis keeps faces and after any choice about people,
 * here or synced. Hidden photos are grouped like any other; every query that shows people
 * leaves them out.
 *
 * Changing a group nobody named first makes it a person: every face of the group is confirmed
 * as theirs ([own]), so it outlives regrouping and new models.
 *
 * @param derived the faces analysis kept, with their neighbour lists and groups.
 * @param catalog where the mirror is kept, beside what browsing joins it with.
 * @param choices the user's choices about people.
 * @param timing told how long each refresh took, for the log.
 */
class People(
    private val derived: DerivedStore,
    private val catalog: CatalogDatabase,
    private val choices: PersonChoices,
    /** Told after each change the user made here, so it syncs. */
    private val changed: () -> Unit = {},
    private val timing: (String) -> Unit = {},
) {
    private val q = catalog.peopleQueries

    /** What a change to a person did. */
    sealed interface Outcome {
        data class Done(val id: String) : Outcome

        /** No such person or group now. */
        data object NotFound : Outcome
    }

    /** What [merge] or [answer] did: [Done] with what [undo] takes back. */
    sealed interface Undoable {
        data class Done(val id: String, val undo: PersonChoices.Undo) : Undoable

        data object NotFound : Undoable
    }

    /**
     * A group, or another [person], suggested for a person: its ID, faces (least like the
     * person first, at most [SHOWN]) and how alike it is ([State.likeness], on average).
     */
    data class Suggestion(val group: String, val faces: List<FaceKey>, val score: Float, val person: Boolean = false)

    /** Part of a person for Split: faces grouping holds tightly together, and whether they came with a merge. */
    data class Part(val faces: List<FaceKey>, val merged: Boolean = false)

    /** The last refresh's result, for suggestions, the picker and Split. */
    @Volatile private var last: State? = null

    /** Makes the mirror again from the faces kept now and the user's choices. */
    @Synchronized
    fun refresh() {
        val started = System.nanoTime()
        val content = q.faceContent().executeAsList().associateBy { it.content_key }
        val snapshot = derived.faces()
        val faces =
            snapshot.rows.mapNotNull { row ->
                val photo = content[row.contentKey] ?: return@mapNotNull null
                val box = row.box ?: return@mapNotNull null
                Face(
                    row.id,
                    FaceKey(Fingerprint(photo.fingerprint), box),
                    row.contentKey,
                    row.quality,
                    taken = photo.taken_at,
                )
            }
        val state =
            assign(faces, snapshot.lists, snapshot.vectors, choices.folded(), derived.grouping()) { derived.keep(it) }
        last = state
        write(state.mirror)
        // The groups made persons are in the mirror as those persons now.
        made.clear()
        timing("people ${faces.size} faces ${(System.nanoTime() - started) / 1_000_000}ms")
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

    /** Names [id], or takes the name away with null. */
    fun rename(id: String, name: AlbumName?): Outcome = edit(id) { choices.rename(it, name) }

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
     * Merges [others] into [into] ([PersonChoices.merge]), named [name] when given; groups
     * among them become persons first.
     */
    @Synchronized
    fun merge(into: String, others: Collection<String>, name: AlbumName? = null): Undoable {
        // Checked before anything is written, so a merge that can't be done makes no person of a group.
        val asked = others.distinct()
        if (asked.isEmpty() || into in asked || (asked + into).any { !exists(it) }) return Undoable.NotFound
        val target = own(into) ?: return Undoable.NotFound
        val owned = asked.map { own(it) ?: return Undoable.NotFound }
        val undo = choices.merge(target, owned, name) ?: return Undoable.NotFound
        changed()
        return Undoable.Done(target, undo)
    }

    /** Takes back a [merge] or an [answer]. */
    fun undo(undo: PersonChoices.Undo) {
        choices.undo(undo)
        changed()
    }

    /** Says [face] is not a face ([ignored]), or takes that back. */
    fun ignore(face: FaceKey, ignored: Boolean) {
        choices.ignore(face, ignored)
        changed()
    }

    /**
     * What may be [id] (a person or a group), most alike first, at most [SUGGESTIONS]: groups
     * no one has, and other persons ([Suggestion.person]), that [id]'s rejections and photos
     * don't rule out ([suggest]). Empty before the first [refresh].
     */
    fun suggestions(id: String): List<Suggestion> = last?.let { suggest(it, id) }.orEmpty()

    /**
     * The persons [face] looks most like, most alike first, at most [CANDIDATES], by
     * [State.likeness] to each one's reference faces. Empty when the face is unknown or no one is named.
     */
    fun candidates(face: FaceKey): List<String> {
        val state = last ?: return emptyList()
        val asked = state.byKey[face]?.takeIf { state.vectors.has(it.face.id) } ?: return emptyList()
        val at = state.vectors.indexOf(asked.face.id)
        return state.references.keys
            .filter { !it.startsWith(GROUP) && it !in state.hidden }
            .map { it to state.likeness(at, it) }
            .sortedWith(compareByDescending<Pair<String, Float>> { it.second }.thenBy { it.first })
            .take(CANDIDATES)
            .map { it.first }
    }

    /**
     * [id]'s faces in the parts grouping holds tightly together, for Split; largest first. A
     * part mostly of faces the user confirmed for a person since merged into [id] is marked
     * [Part.merged], so a wrong merge shows.
     */
    fun parts(id: String): List<Part> {
        val state = last ?: return emptyList()
        return state
            .facesOf(id)
            .groupBy { it.tight ?: -it.face.id }
            .values
            .sortedWith(compareByDescending<List<Placed>> { it.size }.thenBy { it.minOf { p -> p.face.id } })
            .map { part ->
                Part(
                    part.sortedByDescending { clarity(it.face.quality) }.map { it.face.key },
                    merged = part.count { it.face.id in state.mergedIn } * 2 > part.size,
                )
            }
    }

    /** Groups made persons since the mirror was last made, so a second edit before then finds the same person. */
    private val made = HashMap<String, String>()

    private fun exists(id: String): Boolean =
        if (id.startsWith(GROUP)) {
            id in made || q.facesOf(id).executeAsList().isNotEmpty()
        } else {
            id in choices.folded().persons
        }

    /** The person [id] is in the user's choices, made now from its group if it is one; null when neither. */
    @Synchronized
    private fun own(id: String): String? {
        if (!id.startsWith(GROUP)) return id.takeIf { it in choices.folded().persons }
        made[id]?.let { return it }
        val faces = q.facesOf(id).executeAsList().mapNotNull { FaceKey.parse(it.face_key) }
        if (faces.isEmpty()) return null
        return choices.create(faces).also { made[id] = it }
    }

    @Synchronized
    private fun edit(id: String, change: (String) -> Boolean): Outcome {
        val person = own(id) ?: return Outcome.NotFound
        if (!change(person)) return Outcome.NotFound
        changed()
        return Outcome.Done(person)
    }

    /** A face analysis kept: its ID in `derived.db`, key, photo and quality. */
    internal class Face(
        val id: Long,
        val key: FaceKey,
        val content: String,
        val quality: FaceQuality,
        val tier: FaceQuality.Tier = quality.tier(),
        /** When its photo was taken, in milliseconds as `asset.local_date_time`; 0 when unknown. */
        val taken: Long = 0,
    )

    /** Where a face ended up: its [person] (or group nobody named), [how], and its group and tight group. */
    internal class Placed(val face: Face, val person: String?, val how: String?, val group: Long?, val tight: Long?)

    /** The mirror's rows. */
    internal class Mirror(val persons: List<People_person>, val faces: List<People_face>)

    /**
     * A refresh's result: every face placed, the mirror made from them, and what suggestions,
     * the picker and Split read: the faces' [vectors], each person's [references] (indices
     * into [vectors]), the [hidden] persons, and the faces the user confirmed for a person
     * since merged into another ([mergedIn]).
     */
    internal class State(
        val placed: List<Placed>,
        val mirror: Mirror,
        private val rejections: Map<String, Set<Long>>,
        val vectors: FaceGraph.Vectors,
        val references: Map<String, IntArray>,
        val hidden: Set<String>,
        val mergedIn: Set<Long>,
    ) {
        val byKey: Map<FaceKey, Placed> = placed.associateBy { it.face.key }
        val groups: Map<Long, List<Placed>> = placed.filter { it.group != null }.groupBy { it.group!! }
        private val byPerson: Map<String, List<Placed>> = placed.filter { it.person != null }.groupBy { it.person!! }

        fun facesOf(id: String): List<Placed> = byPerson[id].orEmpty()

        /** The faces rejected for [id]. */
        fun rejected(id: String): Set<Long> = rejections[id].orEmpty()

        /**
         * How much vector [at] looks like person [id]: its mean cosine to the [NEAREST] of their
         * references nearest to it, so a child is matched with the faces of the age they were
         * then, not the average of every year; −1 when they have none.
         */
        fun likeness(at: Int, id: String): Float {
            val refs = references[id] ?: return -1f
            val best = FloatArray(minOf(NEAREST, refs.size)) { -2f }
            for (r in refs) {
                val c = vectors.cosine(at, r)
                if (c <= best[best.size - 1]) continue
                var i = best.size - 1
                while (i > 0 && best[i - 1] < c) {
                    best[i] = best[i - 1]
                    i--
                }
                best[i] = c
            }
            return best.average().toFloat()
        }
    }

    /**
     * How a face joins a person by its nearest faces' vote:
     * - [k]: the nearest faces counted that belong to someone;
     * - [min]: of them, at least this many must be the person's;
     * - [floor]: only neighbours at least this close count;
     * - [fair]: for a fair face, the floor is higher by this much.
     */
    internal data class Vote(val k: Int, val min: Int, val floor: Float, val fair: Float) {
        companion object {
            val DEFAULT = Vote(k = 5, min = 3, floor = 0.45f, fair = 0.05f)
        }
    }

    internal companion object {
        /** The ID prefix of a group nobody named yet. */
        const val GROUP = "group:"

        /** Overlap at which a face the user decided on is the face found now. */
        const val MATCH = 0.5f

        /** By how much a person must beat the next to take a face by vote or in a split group. */
        const val LEAD = 0.05f

        /** Likeness ([State.likeness], on average) below which a group is not suggested. */
        const val SUGGEST_FLOOR = 0.35f

        /** Suggestions per person at most. */
        const val SUGGESTIONS = 20

        /** People the picker offers. */
        const val CANDIDATES = 5

        /** Reference faces per person per year of photos. */
        const val PER_YEAR = 8

        /** A person's references nearest a face, whose mean is how much it looks like them. */
        const val NEAREST = 3

        /** Faces of a candidate scored for a suggestion, its clearest. */
        const val SAMPLE = 20

        /** Candidates scored in full for a suggestion, the nearest by centre. */
        const val SHORTLIST = 60

        /** Faces rejected for a person at which a group, or person, is refused for them. */
        const val REFUSED = 3

        /** Likeness below which another person is not suggested as the same one: a yes merges two people. */
        const val SAME_FLOOR = 0.45f

        /** A year, in milliseconds. */
        private const val YEAR = 31_557_600_000L

        /** Keys per `IN` list, well under SQLite's variable limit. */
        const val CHUNK = 500

        const val CONFIRMED = "confirmed"
        const val GROUPED = "grouped"

        /** How clear a face is, for covers and order: its tier first, then the detector's score. */
        fun clarity(quality: FaceQuality): Double =
            quality.score.toDouble() -
                when (quality.tier()) {
                    FaceQuality.Tier.Good -> 0.0
                    FaceQuality.Tier.Fair -> 1.0
                    FaceQuality.Tier.Poor -> 2.0
                }

        /**
         * The steps of the class, as a pure function of the faces, their neighbour [lists] and
         * [vectors], the user's choices, and the [previous] grouping (for group IDs); [keep] is
         * handed the new grouping. [rules], [vote] and [lead] are measured.
         */
        fun assign(
            all: List<Face>,
            lists: Map<Long, FaceGraph.Near>,
            vectors: FaceGraph.Vectors,
            chosen: PersonChoices.Folded,
            previous: FaceGroups.Grouping,
            rules: FaceGroups.Rules = FaceGroups.Rules.MOBILEFACENET,
            vote: Vote = Vote.DEFAULT,
            lead: Float = LEAD,
            keep: (FaceGroups.Grouping) -> Unit = {},
        ): State {
            // 1. One face per key, the lowest ID standing; boxes that are not a face leave.
            val unique = all.groupBy { it.key }.map { (_, same) -> same.minBy { it.id } }
            val uniqueOnPhoto = unique.groupBy { it.key.fingerprint }
            val notFaces =
                chosen.ignored.mapNotNullTo(
                    mutableSetOf(),
                ) { key -> match(uniqueOnPhoto[key.fingerprint].orEmpty(), key)?.id }
            val faces = unique.filter { it.id !in notFaces && vectors.has(it.id) }.sortedBy { it.id }
            val onPhoto = faces.groupBy { it.key.fingerprint }

            // 2. The user's decisions, matched to the faces found now. Each counts for the person
            // it resolves to (merges followed); per person and face the newest decision stands,
            // and of several persons confirmed on one face, the newest confirmation.
            val newest = HashMap<Long, HashMap<String, PersonChoices.Decision>>()
            // Faces a person merged since into another was confirmed as, by where they went.
            val cameWith = HashMap<Long, MutableSet<String>>()
            for ((id, decided) in chosen.faces) {
                val person = chosen.resolve(id) ?: continue
                for ((key, decision) in decided) {
                    val face = match(onPhoto[key.fingerprint].orEmpty(), key) ?: continue
                    val byPerson = newest.getOrPut(face.id) { HashMap() }
                    if (byPerson[person]?.let { it < decision } != false) byPerson[person] = decision
                    if (id != person && decision.confirmed) cameWith.getOrPut(face.id) { HashSet() } += person
                }
            }
            val confirmed = HashMap<Long, String>()
            val rejected = HashMap<Long, Set<String>>()
            for ((face, byPerson) in newest) {
                byPerson.entries
                    .filter { it.value.confirmed }
                    .maxByOrNull { it.value }
                    ?.let { confirmed[face] = it.key }
                rejected[face] = byPerson.filterValues { !it.confirmed }.keys
            }

            val rejectedFor = HashMap<String, MutableSet<Long>>()
            rejected.forEach { (face, persons) ->
                persons.forEach { rejectedFor.getOrPut(it) { mutableSetOf() } += face }
            }

            /** Whether a face rejected for [p] is among [f]'s neighbours nearer than [nearest]: then [f] isn't given to [p]. */
            fun nearerRejected(f: Face, p: String, nearest: Float): Boolean {
                val against = rejectedFor[p] ?: return false
                val near = lists[f.id] ?: return false
                return (0 until near.size).any { near.ids[it] in against && near.scores[it] > nearest }
            }

            // 3. Grouping, never across faces confirmed for two people, or a face confirmed for
            // someone and one rejected for them.
            val grouping =
                FaceGroups.group(
                    faces.map {
                        FaceGroups.Face(it.id, it.content, it.tier, confirmed[it.id], rejected[it.id].orEmpty())
                    },
                    lists,
                    vectors,
                    rules,
                    previous = previous.placed.mapValues { it.value.group },
                    nextId = previous.nextId,
                )
            keep(grouping)

            // 4. Each group's person: the one its confirmed faces name, split when they name several.
            val person = HashMap<Long, String>()
            val how = HashMap<Long, String>()
            confirmed.forEach { (face, p) ->
                person[face] = p
                how[face] = CONFIRMED
            }
            val members = sortedMapOf<Long, MutableList<Face>>()
            for (f in faces) grouping.placed[f.id]?.let { members.getOrPut(it.group) { mutableListOf() } += f }
            for ((gid, inside) in members) {
                val named = inside.mapNotNull { confirmed[it.id] }.toSortedSet()
                val rest = inside.filter { it.id !in confirmed }
                when (named.size) {
                    0 -> {
                        rest.forEach {
                            person[it.id] = GROUP + gid
                            how[it.id] = GROUPED
                        }
                    }

                    1 -> {
                        val p = named.first()
                        val group = inside.mapTo(HashSet()) { it.id }
                        for (f in rest) {
                            if (p in rejected[f.id].orEmpty()) continue
                            if (nearerRejected(f, p, nearestIn(lists[f.id], group))) continue
                            person[f.id] = p
                            how[f.id] = GROUPED
                        }
                    }

                    else -> {
                        // Each other face goes to the person whose confirmed faces here it is clearly nearest.
                        val sums = HashMap<String, FloatArray>()
                        val counts = HashMap<String, Int>()
                        for (f in inside) {
                            val p = confirmed[f.id] ?: continue
                            vectors.addTo(sums.getOrPut(p) { FloatArray(vectors.dimension) }, vectors.indexOf(f.id))
                            counts.merge(p, 1, Int::plus)
                        }
                        for (f in rest) {
                            val at = vectors.indexOf(f.id)
                            val ranked =
                                sums.entries
                                    .filter { it.key !in rejected[f.id].orEmpty() }
                                    .map { it.key to vectors.dot(at, it.value) / counts.getValue(it.key) }
                                    .sortedWith(
                                        compareByDescending<Pair<String, Float>> { it.second }.thenBy { it.first },
                                    )
                            val best = ranked.firstOrNull() ?: continue
                            val theirs = inside.filter { confirmed[it.id] == best.first }.mapTo(HashSet()) { it.id }
                            if (best.second - (ranked.getOrNull(1)?.second ?: -1f) >= lead &&
                                !nearerRejected(f, best.first, nearestIn(lists[f.id], theirs))
                            ) {
                                person[f.id] = best.first
                                how[f.id] = GROUPED
                            }
                        }
                    }
                }
            }

            // 5. Votes: a face no person's group holds joins whoever its nearest faces mostly are,
            // counting only neighbours at the floor or nearer (the lists run nearest first).
            val at = HashMap<Long, Face>(faces.size * 2).apply { faces.forEach { put(it.id, it) } }
            val voted = HashMap<Long, String>()
            for (f in faces) {
                if (f.tier == FaceQuality.Tier.Poor || f.id in confirmed) continue
                val current = person[f.id]
                if (current != null && !current.startsWith(GROUP)) continue
                // Only faces alone in their group: a group of several is the user's to accept.
                if (current != null && members[grouping.placed.getValue(f.id).group]!!.size > 1) continue
                val near = lists[f.id] ?: continue
                val floor = vote.floor + if (f.tier == FaceQuality.Tier.Fair) vote.fair else 0f
                val votes = mutableListOf<Pair<String, Float>>()
                for (e in 0 until near.size) {
                    if (votes.size == vote.k || near.scores[e] < floor) break
                    val other = near.ids[e]
                    if (other !in at) continue
                    val p = person[other]?.takeIf { !it.startsWith(GROUP) } ?: continue
                    votes += p to near.scores[e]
                }
                val counts = votes.groupingBy { it.first }.eachCount()
                val winner =
                    counts.entries
                        .sortedWith(
                            compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key },
                        ).firstOrNull()
                        ?: continue
                val p = winner.key
                if (winner.value < vote.min || counts.values.count { it == winner.value } > 1) continue
                val nearest = votes.first { it.first == p }.second
                val other = votes.firstOrNull { it.first != p }?.second
                if (other != null && nearest - other < lead) continue
                if (p in rejected[f.id].orEmpty() || nearerRejected(f, p, nearest)) continue
                voted[f.id] = p
            }
            voted.forEach { (face, p) ->
                person[face] = p
                how[face] = GROUPED
            }

            // 6. At most one face per photo for a person, unless the user confirmed more: the clearest stays.
            for ((_, inPhoto) in faces.groupBy { it.content }) {
                val byPerson = inPhoto.filter { how[it.id] == GROUPED }.groupBy { person.getValue(it.id) }
                for ((p, theirs) in byPerson) {
                    val sure = inPhoto.any { confirmed[it.id] == p }
                    val stay =
                        if (sure) {
                            null
                        } else {
                            theirs.maxWith(
                                compareBy<Face> { clarity(it.quality) }.thenByDescending { it.id },
                            )
                        }
                    theirs.filter { it !== stay }.forEach {
                        person.remove(it.id)
                        how.remove(it.id)
                    }
                }
            }

            val placed =
                faces.map { f ->
                    val g = grouping.placed[f.id]
                    Placed(f, person[f.id], how[f.id], g?.group, g?.tight)
                }
            val rows =
                placed.map { p ->
                    val f = p.face
                    People_face(
                        f.key.toString(),
                        f.key.fingerprint.hex,
                        f.content,
                        f.key.box.x0
                            .toLong(),
                        f.key.box.y0
                            .toLong(),
                        f.key.box.x1
                            .toLong(),
                        f.key.box.y1
                            .toLong(),
                        clarity(f.quality),
                        p.person,
                        p.how,
                        p.group,
                        p.tight,
                    )
                }
            // Groups nobody named show from two photos; smaller ones only wait to be suggested.
            val shownGroups =
                placed
                    .filter { it.person?.startsWith(GROUP) == true }
                    .groupBy { it.person!! }
                    .filterValues { inside -> inside.mapTo(HashSet()) { it.face.content }.size >= 2 }
                    .keys
                    .toSortedSet()
            val persons =
                chosen.persons.values.sortedBy { it.id }.map { p ->
                    val cover =
                        p.cover
                            ?.let { match(onPhoto[it.fingerprint].orEmpty(), it) }
                            ?.key
                            ?.toString()
                    People_person(p.id, p.name, if (p.hidden) 1 else 0, cover)
                } + shownGroups.map { People_person(it, null, 0, null) }
            val mirrorFaces =
                rows.map {
                    if (it.person_id?.startsWith(GROUP) == true &&
                        it.person_id !in shownGroups
                    ) {
                        it.copy(person_id = null)
                    } else {
                        it
                    }
                }
            val rejections = rejectedFor.mapValues { it.value.toSet() }
            return State(
                placed,
                Mirror(persons, mirrorFaces),
                rejections,
                vectors,
                references(placed, vectors),
                chosen.persons.values
                    .filter { it.hidden }
                    .mapTo(HashSet()) { it.id },
                cameWith.filter { (face, into) -> confirmed[face] in into }.keys,
            )
        }

        /**
         * Each person's and group's reference faces: the confirmed ones (all of a group's, or a
         * person's when none of theirs is confirmed yet), the [PER_YEAR] clearest of each year
         * their photos span, so they stand for every age the person was photographed at.
         */
        private fun references(placed: List<Placed>, vectors: FaceGraph.Vectors): Map<String, IntArray> =
            placed
                .filter { it.person != null }
                .groupBy { it.person!! }
                .mapValues { (_, theirs) ->
                    val sure = theirs.filter { it.how == CONFIRMED }.ifEmpty { theirs }
                    sure
                        .groupBy { it.face.taken / YEAR }
                        .toSortedMap()
                        .values
                        .flatMap { year ->
                            year
                                .sortedWith(
                                    compareByDescending<Placed> { clarity(it.face.quality) }.thenBy { it.face.id },
                                ).take(PER_YEAR)
                        }.map { vectors.indexOf(it.face.id) }
                        .toIntArray()
                }

        /**
         * [People.suggestions] for [id] in [state], with [floor] and [top] in place of
         * [SUGGEST_FLOOR] and [SUGGESTIONS]. A candidate is scored by the mean [State.likeness]
         * of its faces to [id] (at most [SAMPLE] of its clearest), after a cheap first cut by its
         * centre ([SHORTLIST] kept). Left out:
         * - groups someone has, and groups with no good face;
         * - what [id] refused: [REFUSED] or more of its faces, or half of them, rejected for [id];
         * - what shares more than a tenth of its photos with [id] (someone beside them);
         * - other persons under [SAME_FLOOR], and hidden ones.
         */
        fun suggest(state: State, id: String, floor: Float = SUGGEST_FLOOR, top: Int = SUGGESTIONS): List<Suggestion> {
            val vectors = state.vectors
            val refs = state.references[id] ?: return emptyList()
            val photos = state.facesOf(id).mapTo(HashSet()) { it.face.content }
            val rejected = state.rejected(id)
            val centre = FloatArray(vectors.dimension).also { c -> refs.forEach { vectors.addTo(c, it) } }

            class Candidate(val id: String, val faces: List<Placed>, val person: Boolean)
            val candidates =
                state.groups
                    .filter { (gid, members) ->
                        GROUP + gid != id && members.all { it.person == null || it.person.startsWith(GROUP) } &&
                            members.any { it.face.tier == FaceQuality.Tier.Good }
                    }.map { (gid, members) -> Candidate(GROUP + gid, members, person = false) } +
                    state.references.keys
                        .filter { !it.startsWith(GROUP) && it != id && it !in state.hidden }
                        .map { Candidate(it, state.facesOf(it), person = true) }
            return candidates
                .asSequence()
                .filter { c ->
                    val refused = c.faces.count { it.face.id in rejected }
                    refused < REFUSED && refused * 2 < c.faces.size &&
                        c.faces.mapTo(HashSet()) { it.face.content }.count { it in photos } * 10 <= c.faces.size
                }.map { c ->
                    c to
                        c.faces.sumOf { vectors.dot(vectors.indexOf(it.face.id), centre).toDouble() } / c.faces.size
                }.sortedWith(compareByDescending<Pair<Candidate, Double>> { it.second }.thenBy { it.first.id })
                .take(SHORTLIST)
                .mapNotNull { (c, _) ->
                    val sample =
                        c.faces
                            .filter { it.face.id !in rejected }
                            .sortedWith(compareByDescending<Placed> { clarity(it.face.quality) }.thenBy { it.face.id })
                            .take(SAMPLE)
                            .map { it to state.likeness(vectors.indexOf(it.face.id), id) }
                    if (sample.isEmpty()) return@mapNotNull null
                    val score = sample.sumOf { it.second.toDouble() }.toFloat() / sample.size
                    if (score < if (c.person) maxOf(floor, SAME_FLOOR) else floor) return@mapNotNull null
                    val shown =
                        if (c.person) {
                            sample
                        } else {
                            c.faces.filter { it.face.id !in rejected }.map {
                                it to
                                    state.likeness(vectors.indexOf(it.face.id), id)
                            }
                        }
                    Suggestion(c.id, shown.sortedBy { it.second }.map { it.first.face.key }, score, c.person)
                }.sortedWith(compareByDescending<Suggestion> { it.score }.thenBy { it.group })
                .take(top)
                .toList()
        }

        /** The cosine of the nearest of [ids] in neighbour list [near]; −1 when none is there. */
        private fun nearestIn(near: FaceGraph.Near?, ids: Set<Long>): Float {
            if (near == null) return -1f
            for (e in 0 until near.size) if (near.ids[e] in ids) return near.scores[e]
            return -1f
        }

        /** The face among [faces] (those on [key]'s photo) that overlaps [key]'s box most, at least [MATCH]. */
        private fun match(faces: List<Face>, key: FaceKey): Face? =
            faces
                .map { it to it.key.box.iou(key.box) }
                .filter { it.second >= MATCH }
                .maxWithOrNull(compareBy<Pair<Face, Float>> { it.second }.thenByDescending { it.first.id })
                ?.first
    }
}
