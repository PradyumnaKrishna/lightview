// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.data.choices

import `in`.onpy.lightview.engine.data.choices.ChoiceLog.Companion.OFF
import `in`.onpy.lightview.engine.data.choices.ChoiceLog.Companion.ON
import `in`.onpy.lightview.engine.data.choices.ChoiceLog.Companion.SWITCH
import `in`.onpy.lightview.engine.data.choices.ChoiceLog.Op
import `in`.onpy.lightview.engine.data.db.IN_CHUNK
import `in`.onpy.lightview.engine.data.identity.DisplayName
import `in`.onpy.lightview.engine.data.identity.FaceBox
import `in`.onpy.lightview.engine.data.identity.FaceKey
import `in`.onpy.lightview.engine.data.identity.Fingerprint
import `in`.onpy.lightview.engine.user.db.Person_face
import `in`.onpy.lightview.engine.user.db.UserDatabase
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID
import `in`.onpy.lightview.engine.user.db.Person as PersonRow

/**
 * Kept in the choice log so they sync and are backed up like marks. Faces are named by [FaceKey], never
 * a detector's row, so every choice outlives regrouping and new models. A choice arriving later for a
 * merged person lands on the person it was merged into ([Folded.resolve]).
 */
class PersonChoices internal constructor(private val log: ChoiceLog, kind: Kind, user: UserDatabase) {
    private val choices = user.userQueries
    private val rows = user.peopleQueries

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

    /** Each key a change wrote, with its value before and the operation that wrote it. */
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

    /** Counts up after every write touching people's choices, here or merged, so `ml/People` regroups. */
    val changeCount: StateFlow<Long> = kind.changeCount

    /** Unchanged while nothing about people was written, so a fold is still current. */
    val changes: Long get() = changeCount.value

    fun folded(): Folded =
        log.locked {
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
        log.locked {
            val merged = rows.merges().executeAsList().associate { it.id to it.into_id }
            val persons = listOfNotNull(person(id)).associateBy { it.id }
            val within = Folded(persons, emptyMap(), merged, emptySet())
            val ids = merged.keys.filter { within.resolve(it) == id } + id
            within.copy(faces = decisions(ids.chunked(IN_CHUNK).flatMap { rows.personFacesOf(it).executeAsList() }))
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
    fun create(faces: Collection<FaceKey>, name: DisplayName? = null): String {
        val id = UUID.randomUUID().toString()
        log.write(creation(id, faces, name), copy = {})
        return id
    }

    fun createUndoable(faces: Collection<FaceKey>, name: DisplayName?): Pair<String, Undo> {
        val id = UUID.randomUUID().toString()
        return id to undoable(creation(id, faces, name))
    }

    private fun creation(id: String, faces: Collection<FaceKey>, name: DisplayName?): List<Op> =
        listOfNotNull(
            Op(id, PERSON, value = ON),
            name?.let { Op(id, PERSON_NAME, value = it.value) },
        ) + faces.map { Op(id, PERSON_FACE, it.toString(), ON) }

    /** Null, writing nothing, when there is no such person. */
    fun rename(id: String, name: DisplayName?): Undo? =
        log.locked { if (has(id)) undoable(listOf(Op(id, PERSON_NAME, value = name?.value))) else null }

    fun setHidden(id: String, hidden: Boolean): Boolean =
        personWrite(id) { listOf(Op(id, PERSON_HIDDEN, value = if (hidden) ON else OFF)) }

    /** Null, writing nothing, when there is no such person. */
    fun setCover(id: String, face: FaceKey): Undo? =
        log.locked { if (has(id)) undoable(listOf(Op(id, PERSON_COVER, value = face.toString()))) else null }

    /** Either answer holds over anything grouping finds. */
    fun decide(id: String, faces: Collection<FaceKey>, confirmed: Boolean): Boolean =
        personWrite(id) { faces.map { Op(id, PERSON_FACE, it.toString(), if (confirmed) ON else OFF) } }

    /** Null, writing nothing, when there is no such person or nothing to say. */
    fun answer(id: String, yes: Collection<FaceKey>, no: Collection<FaceKey>): Undo? =
        log.locked {
            if (!has(id) || (yes.isEmpty() && no.isEmpty())) return@locked null
            undoable(
                yes.map { Op(id, PERSON_FACE, it.toString(), ON) } +
                    no.filter { it !in yes }.map { Op(id, PERSON_FACE, it.toString(), OFF) },
            )
        }

    fun ignore(face: FaceKey, ignored: Boolean) =
        log.write(
            listOf(Op(face.fingerprint.hex, FACE_IGNORED, face.box.toString(), if (ignored) ON else OFF)),
            copy = {},
        )

    /**
     * [into]'s own decisions on a face win over [others]'; it keeps its name, else takes the first of theirs.
     * Null, writing nothing, when any is not a person or [others] holds [into].
     */
    fun merge(into: String, others: Collection<String>): Undo? =
        log.locked {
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
                    value = choices.winnerOp(it.subject, it.field, it.item)?.value ?: cleared(it.field),
                    id = null,
                )
            }
        log.write(written, copy = {})
        return Undo(before.zip(written.map { it.id!! }))
    }

    /** Writes the old values as new choices; a key changed since, here or elsewhere, keeps that newer change. */
    fun undo(undo: Undo) =
        log.locked {
            log.write(
                undo.keys
                    .filter { (key, op) ->
                        choices.winnerOp(key.subject, key.field, key.item)?.id == op
                    }.map { it.first },
                copy = {},
            )
        }

    private fun personWrite(id: String, changes: () -> List<Op>): Boolean =
        log.locked {
            if (!has(id)) return@locked false
            log.write(changes(), copy = {})
            true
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

        /** "No choice" for [field]: what undo writes back for a key that had none. */
        fun cleared(field: String): String? = if (field == PERSON) OFF else null
    }

    internal class Kind(user: UserDatabase) : ChoiceKind {
        private val choices = user.userQueries
        private val rows = user.peopleQueries
        private val changed = MutableStateFlow(0L)

        val changeCount: StateFlow<Long> = changed.asStateFlow()

        override val fields = FIELDS

        override fun isWellFormed(op: LoggedOp): Boolean =
            with(op) {
                when (field) {
                    PERSON, PERSON_HIDDEN -> {
                        isPersonId(subject) && item.isEmpty() && value in SWITCH
                    }

                    PERSON_NAME -> {
                        isPersonId(subject) && item.isEmpty() &&
                            (value == null || DisplayName.parse(value)?.value == value)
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

        override fun fold(keys: Set<Pair<String, String>>) {
            val (ignored, persons) = keys.partition { it.second == FACE_IGNORED }
            persons.mapTo(mutableSetOf()) { it.first }.forEach(::foldPerson)
            ignored.mapTo(mutableSetOf()) { it.first }.forEach(::foldIgnored)
        }

        override fun written() {
            changed.value++
        }

        /** A merged or removed person loses its row, but its faces stay for `ml/People` to carry to where it went. */
        private fun foldPerson(id: String) {
            fun won(field: String) = choices.winnerOp(id, field)?.value
            if (won(PERSON) == ON) {
                rows.putPerson(
                    PersonRow(id, won(PERSON_NAME), if (won(PERSON_HIDDEN) == ON) 1 else 0, won(PERSON_COVER)),
                )
            } else {
                rows.removePerson(id)
            }
            val into = won(MERGED_INTO)
            if (into != null) rows.setMerged(id, into) else rows.clearMerged(id)
            rows.clearFacesOf(id)
            choices.itemWinnerOps(id, PERSON_FACE).forEach {
                val value = it.value ?: return@forEach
                rows.putPersonFace(Person_face(id, it.item, if (value == ON) 1 else 0, it.at, it.n, it.id))
            }
        }

        private fun foldIgnored(fingerprint: String) {
            rows.clearIgnoredOf(fingerprint)
            choices.itemWinnerOps(fingerprint, FACE_IGNORED).filter { it.value == ON }.forEach {
                rows.setIgnored(fingerprint, it.item)
            }
        }

        private val uuidText = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

        private fun isPersonId(id: String) = uuidText.matches(id)
    }
}
