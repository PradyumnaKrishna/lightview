// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.user

import `in`.onpy.lightview.engine.user.UserData.Companion.OFF
import `in`.onpy.lightview.engine.user.UserData.Companion.ON
import `in`.onpy.lightview.engine.user.UserData.Companion.SWITCH
import `in`.onpy.lightview.engine.user.UserData.LoggedOp
import `in`.onpy.lightview.engine.user.UserData.Op
import `in`.onpy.lightview.engine.user.db.PeopleQueries
import `in`.onpy.lightview.engine.user.db.Person_face
import java.util.UUID
import `in`.onpy.lightview.engine.user.db.Person as PersonRow

/**
 * The user's choices about people, kept in the choice log ([UserData]) so they sync and are
 * backed up like albums: persons with a name, hidden or not, a cover; faces confirmed as a
 * person or rejected from one; merges; boxes that are not a face. Faces are named by
 * [FaceKey], never by a detector's row, so every choice outlives regrouping and new models.
 *
 * Owns the people fields of the log: what each holds ([isWellFormed], checked when merged), what "no choice" is
 * ([cleared]) and how they fold into `user.db`'s people tables ([fold]). Owns too the invariants
 * of the choices themselves: a person exists only once made ([create]); a merged person's faces
 * and name go to the person it was merged into, and a choice that arrives later for it lands
 * there too ([Folded.resolve]). Who is in which photo is `ml/People`'s.
 */
class PersonChoices internal constructor(private val data: UserData, private val rows: PeopleQueries) {
    /** [name] null until named; [cover] null for People's pick. */
    data class Person(val id: String, val name: String?, val hidden: Boolean, val cover: FaceKey?)

    /** Ordered by place in the log: of several persons' choices on one face, the newest stands. */
    data class Decision(val confirmed: Boolean, val at: Long, val n: Long, val op: String) : Comparable<Decision> {
        override fun compareTo(other: Decision) = compareValuesBy(this, other, { it.at }, { it.n }, { it.op })
    }

    data class Folded(
        val persons: Map<String, Person>,
        val faces: Map<String, Map<FaceKey, Decision>>,
        val merged: Map<String, String>,
        val ignored: Set<FaceKey>,
    ) {
        /** Null when [id]'s merges lead to nobody (removed, or merged into a person since removed). */
        fun resolve(id: String): String? {
            var at = id
            val seen = mutableSetOf<String>()
            while (at !in persons) {
                if (!seen.add(at)) return null
                at = merged[at] ?: return null
            }
            return at
        }

        fun newest(): Map<String, Map<FaceKey, Decision>> {
            val byPerson = HashMap<String, HashMap<FaceKey, Decision>>()
            for ((id, decided) in faces) {
                val newest = byPerson.getOrPut(resolve(id) ?: continue) { HashMap() }
                decided.forEach { (face, decision) -> newest.merge(face, decision, ::maxOf) }
            }
            return byPerson
        }
    }

    /** What a change ([merge], [answer]) wrote, for [undo]: each key it wrote, with its value before and the operation written there. */
    class Undo internal constructor(internal val keys: List<Pair<Op, String>>) {
        /** A key both wrote goes back to its value before the creation, guarded by this undo's later operation. */
        internal fun then(creations: List<Undo>): Undo {
            fun key(op: Op) = Triple(op.subject, op.field, op.item)
            val before = creations.flatMap { it.keys }.associateBy { key(it.first) }
            val mine = keys.map { (op, written) -> (before[key(op)]?.first ?: op) to written }
            val written = keys.mapTo(mutableSetOf()) { (op) -> key(op) }
            return Undo(mine + before.filterKeys { it !in written }.values)
        }
    }

    /** Unchanged while nothing about people was written, so a fold is still current. */
    val changes: Long get() = data.peopleChanges.value

    fun folded(): Folded =
        data.locked {
            Folded(
                persons = rows.persons().executeAsList().associate { it.id to it.toPerson() },
                faces = decisions(rows.personFaces().executeAsList()),
                merged = rows.merges().executeAsList().associate { it.id to it.into_id },
                ignored =
                    rows
                        .ignoredFaces()
                        .executeAsList()
                        .mapNotNullTo(mutableSetOf()) { f ->
                            FaceBox.parse(f.box)?.let { FaceKey(Fingerprint(f.fingerprint), it) }
                        },
            )
        }

    fun foldedAbout(id: String): Folded =
        data.locked {
            val merged = rows.merges().executeAsList().associate { it.id to it.into_id }
            val persons = listOfNotNull(person(id)).associateBy { it.id }
            val within = Folded(persons, emptyMap(), merged, emptySet())
            val ids = merged.keys.filter { within.resolve(it) == id } + id
            within.copy(faces = decisions(ids.chunked(CHUNK).flatMap { rows.personFacesOf(it).executeAsList() }))
        }

    private fun decisions(faces: List<Person_face>): Map<String, Map<FaceKey, Decision>> =
        faces
            .mapNotNull { f ->
                FaceKey.parse(f.face)?.let { Triple(f.person_id, it, Decision(f.confirmed != 0L, f.at, f.n, f.op)) }
            }.groupBy({ it.first }, { it.second to it.third })
            .mapValues { it.value.toMap() }

    /** Null when never made, merged or removed. */
    fun person(id: String): Person? = rows.personRow(id).executeAsOneOrNull()?.toPerson()

    private fun PersonRow.toPerson() = Person(id, name, hidden != 0L, cover?.let(FaceKey::parse))

    fun has(id: String): Boolean = rows.personRow(id).executeAsOneOrNull() != null

    /** Kept by its confirmed faces, so the person survives regrouping. Returns its ID. */
    fun create(faces: Collection<FaceKey>, name: AlbumName? = null): String {
        val id = UUID.randomUUID().toString()
        data.writeChoices(creation(id, faces, name))
        return id
    }

    fun createUndoable(faces: Collection<FaceKey>, name: AlbumName?): Pair<String, Undo> {
        val id = UUID.randomUUID().toString()
        return id to undoable(creation(id, faces, name))
    }

    private fun creation(id: String, faces: Collection<FaceKey>, name: AlbumName?): List<Op> =
        listOfNotNull(
            Op(id, PERSON, value = ON),
            name?.let { Op(id, PERSON_NAME, value = it.value) },
        ) + faces.map { Op(id, PERSON_FACE, it.toString(), ON) }

    /** Null, writing nothing, when there is no such person. */
    fun rename(id: String, name: AlbumName?): Undo? =
        data.locked { if (has(id)) undoable(listOf(Op(id, PERSON_NAME, value = name?.value))) else null }

    fun setHidden(id: String, hidden: Boolean): Boolean =
        personWrite(id) { listOf(Op(id, PERSON_HIDDEN, value = if (hidden) ON else OFF)) }

    /** Null leaves the cover to People. */
    fun setCover(id: String, face: FaceKey?): Boolean =
        personWrite(id) { listOf(Op(id, PERSON_COVER, value = face?.toString())) }

    /** Either answer holds over anything grouping finds. */
    fun decide(id: String, faces: Collection<FaceKey>, confirmed: Boolean): Boolean =
        personWrite(id) { faces.map { Op(id, PERSON_FACE, it.toString(), if (confirmed) ON else OFF) } }

    /** Null, writing nothing, when there is no such person or nothing to say. */
    fun answer(id: String, yes: Collection<FaceKey>, no: Collection<FaceKey>): Undo? =
        data.locked {
            if (!has(id) || (yes.isEmpty() && no.isEmpty())) return@locked null
            undoable(
                yes.map { Op(id, PERSON_FACE, it.toString(), ON) } +
                    no.filter { it !in yes }.map { Op(id, PERSON_FACE, it.toString(), OFF) },
            )
        }

    fun ignore(face: FaceKey, ignored: Boolean) =
        data.writeChoices(listOf(Op(face.fingerprint.hex, FACE_IGNORED, face.box.toString(), if (ignored) ON else OFF)))

    /**
     * Merges [others] into person [into]: their confirmed and rejected faces become [into]'s
     * (where [into] has not decided that face itself), and they are gone. [into] keeps its
     * name, else takes the first of theirs. Null, writing nothing, when [into] or any of [others] is not a person, or [others] holds [into].
     */
    fun merge(into: String, others: Collection<String>): Undo? =
        data.locked {
            val folded = folded()
            if (into !in folded.persons || others.isEmpty() || into in others || others.any { it !in folded.persons }) {
                return@locked null
            }
            val own = folded.faces[into].orEmpty()
            val faces = linkedMapOf<FaceKey, Boolean>()
            for (other in others) {
                folded.faces[other].orEmpty().forEach { (face, decision) ->
                    if (face !in own) faces.putIfAbsent(face, decision.confirmed)
                }
            }
            val named =
                others
                    .firstNotNullOfOrNull { folded.persons.getValue(it).name }
                    .takeIf { folded.persons.getValue(into).name == null }
            val changes =
                faces.map { (face, confirmed) -> Op(into, PERSON_FACE, face.toString(), if (confirmed) ON else OFF) } +
                    listOfNotNull(named?.let { Op(into, PERSON_NAME, value = it) }) +
                    others.flatMap { listOf(Op(it, MERGED_INTO, value = into), Op(it, PERSON, value = OFF)) }
            undoable(changes)
        }

    private fun undoable(changes: List<Op>): Undo {
        val written = changes.map { it.copy(id = UUID.randomUUID().toString()) }
        val before =
            written.map {
                it.copy(
                    value = data.winner(it.subject, it.field, it.item)?.value ?: cleared(it.field),
                    id = null,
                )
            }
        data.writeChoices(written)
        return Undo(before.zip(written.map { it.id!! }))
    }

    /**
     * Takes back a [merge], [answer], [rename] or [createUndoable]: each key it wrote goes back to what it was, as a
     * new choice; a key changed since (here or on another device) keeps that newer change.
     */
    fun undo(undo: Undo) =
        data.locked {
            data.writeChoices(
                undo.keys
                    .filter { (key, op) ->
                        data.winner(key.subject, key.field, key.item)?.id == op
                    }.map { it.first },
            )
        }

    private fun personWrite(id: String, changes: () -> List<Op>): Boolean =
        data.locked {
            if (!has(id)) return@locked false
            data.writeChoices(changes())
            true
        }

    /** Runs inside the log's transaction. */
    internal fun fold(keys: List<Pair<String, String>>) {
        keys
            .filter { it.second in FIELDS && it.second != FACE_IGNORED }
            .map { it.first }
            .toSet()
            .forEach(::foldPerson)
        keys
            .filter { it.second == FACE_IGNORED }
            .map { it.first }
            .toSet()
            .forEach(::foldIgnored)
    }

    /** A merged or removed person loses its row, but its faces stay for `ml/People` to carry to where it went. */
    private fun foldPerson(id: String) {
        fun won(field: String) = data.winner(id, field)?.value
        if (won(PERSON) == ON) {
            rows.putPerson(PersonRow(id, won(PERSON_NAME), if (won(PERSON_HIDDEN) == ON) 1 else 0, won(PERSON_COVER)))
        } else {
            rows.removePerson(id)
        }
        val into = won(MERGED_INTO)
        if (into != null) rows.setMerged(id, into) else rows.clearMerged(id)
        rows.clearFacesOf(id)
        data.itemWinners(id, PERSON_FACE).forEach {
            val value = it.value ?: return@forEach
            rows.putPersonFace(Person_face(id, it.item, if (value == ON) 1 else 0, it.at, it.n, it.id))
        }
    }

    private fun foldIgnored(fingerprint: String) {
        rows.clearIgnoredOf(fingerprint)
        data.itemWinners(fingerprint, FACE_IGNORED).filter { it.value == ON }.forEach {
            rows.setIgnored(fingerprint, it.item)
        }
    }

    internal companion object {
        const val PERSON = "person"
        const val PERSON_NAME = "personName"
        const val PERSON_HIDDEN = "personHidden"
        const val PERSON_COVER = "personCover"
        const val PERSON_FACE = "personFace"
        const val MERGED_INTO = "mergedInto"
        const val FACE_IGNORED = "faceIgnored"

        val FIELDS = setOf(PERSON, PERSON_NAME, PERSON_HIDDEN, PERSON_COVER, PERSON_FACE, MERGED_INTO, FACE_IGNORED)

        /** Persons per `IN` list, well under SQLite's variable limit. */
        private const val CHUNK = 500

        val SWITCHED = setOf(PERSON, PERSON_HIDDEN, FACE_IGNORED)

        private val UUID_TEXT = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

        private fun isPersonId(id: String) = UUID_TEXT.matches(id)

        fun isWellFormed(op: LoggedOp): Boolean =
            with(op) {
                when (field) {
                    PERSON, PERSON_HIDDEN -> {
                        isPersonId(subject) && item.isEmpty() && value in SWITCH
                    }

                    PERSON_NAME -> {
                        isPersonId(subject) && item.isEmpty() &&
                            (value == null || AlbumName.parse(value)?.value == value)
                    }

                    PERSON_COVER -> {
                        isPersonId(subject) && item.isEmpty() &&
                            (value == null || FaceKey.parse(value) != null)
                    }

                    PERSON_FACE -> {
                        isPersonId(subject) && FaceKey.parse(item) != null &&
                            (value == null || value in SWITCH)
                    }

                    MERGED_INTO -> {
                        isPersonId(subject) && item.isEmpty() &&
                            (value == null || (isPersonId(value) && value != subject))
                    }

                    FACE_IGNORED -> {
                        Fingerprint.isValid(subject) && FaceBox.parse(item) != null && value in SWITCH
                    }

                    else -> {
                        false
                    }
                }
            }

        /** "No choice" for [field]: what undo writes back for a key that had none. */
        fun cleared(field: String): String? = if (field == PERSON) OFF else null
    }
}
