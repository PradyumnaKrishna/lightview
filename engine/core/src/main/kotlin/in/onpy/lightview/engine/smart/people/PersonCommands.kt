// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.people

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.db.People_face
import `in`.onpy.lightview.engine.data.choices.PersonChoices
import `in`.onpy.lightview.engine.data.identity.DisplayName
import `in`.onpy.lightview.engine.data.identity.FaceKey
import `in`.onpy.lightview.engine.smart.people.People.Before
import `in`.onpy.lightview.engine.smart.people.People.Outcome
import `in`.onpy.lightview.engine.smart.people.People.Undo
import `in`.onpy.lightview.engine.smart.people.People.Undoable

internal class PersonWrites(
    private val catalog: CatalogDatabase,
    private val choices: PersonChoices,
    val moves: PersonMoves,
    val regrouping: PeopleRefresh,
    val changed: () -> Unit,
) {
    private val q = catalog.peopleQueries

    inner class Writes {
        private val steps = ArrayList<() -> Unit>()

        fun add(before: Before = Before(), change: Patch.() -> Unit) {
            steps += { Patch(before).change() }
        }

        fun write() {
            if (steps.isNotEmpty()) catalog.transaction { steps.forEach { it() } }
        }
    }

    /** Writes even when [change] returns early: what [own] made stays. */
    inline fun <T> writing(change: (Writes) -> T): T {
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

    inline fun <T> locked(block: () -> T): T = synchronized(regrouping, block)

    /** The next regroup makes them all again. */
    inner class Patch(private val before: Before) {
        private fun keep(faces: List<People_face>) =
            faces.forEach { before.faces.putIfAbsent(it.face_key, it.person_id to it.how) }

        fun row(id: String) {
            if (id !in before.persons) before.persons[id] = q.person(id).executeAsOneOrNull()
            val person = choices.person(id)
            if (person == null) q.dropPerson(id) else q.putPerson(Mirror.row(person, regrouping.state?.decisions))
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

    fun exists(id: String): Boolean {
        val now = moves.resolve(id)
        return when (Who.of(now)) {
            null -> false
            is Who.Group -> q.facesOf(now).executeAsList().isNotEmpty()
            is Who.Person -> choices.has(now)
        }
    }

    fun own(asked: String, writes: Writes, made: Made? = null, before: Before = Before()): String? {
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

    fun groupFaces(id: String): List<FaceKey>? =
        q
            .facesOf(id)
            .executeAsList()
            .mapNotNull { FaceKey.parse(it.face_key) }
            .ifEmpty { null }

    fun edit(id: String, change: (String) -> Boolean, write: Patch.(String) -> Unit): Outcome =
        locked {
            return writing { writes ->
                val person = own(id, writes) ?: return Outcome.NotFound
                if (!change(person)) return Outcome.NotFound
                writes.add { write(person) }
                Outcome.Done(person)
            }
        }
}

internal class Made(
    val creations: MutableList<PersonChoices.Undo> = mutableListOf(),
    val moved: MutableList<String> = mutableListOf(),
)

/**
 * A command writes the rows it decides at once, so pages show it before the next regroup. Changing a group
 * nobody named makes it a person with every face confirmed, so it outlives regrouping and new models.
 */
class PersonCommands internal constructor(
    private val writer: PersonWrites,
    private val choices: PersonChoices,
    private val moves: PersonMoves,
    catalog: CatalogDatabase,
) {
    private val q = catalog.peopleQueries

    /** Naming one face of a group names the whole group. */
    fun rename(id: String, name: DisplayName?): Undoable =
        writer.locked {
            if (Who.of(id) is Who.Group && moves.resolve(id) == id) {
                val faces = writer.groupFaces(id) ?: return Undoable.NotFound
                val (person, undo) = choices.createUndoable(faces, name)
                return writer.writing { writes ->
                    moves.add(id, person)
                    val before = Before()
                    writes.add(before) { becomes(id, person, faces) }
                    done(person, undo, before, listOf(id))
                }
            }
            return writer.writing { writes ->
                val person = writer.own(id, writes) ?: return Undoable.NotFound
                val undo = choices.rename(person, name) ?: return Undoable.NotFound
                val before = Before()
                writes.add(before) { row(person) }
                done(person, undo, before)
            }
        }

    fun setHidden(id: String, hidden: Boolean): Outcome = writer.edit(id, { choices.setHidden(it, hidden) }) { row(it) }

    fun setCover(id: String, face: FaceKey?): Outcome = writer.edit(id, { choices.setCover(it, face) }) { row(it) }

    fun decide(id: String, faces: Collection<FaceKey>, confirmed: Boolean): Outcome =
        writer.edit(id, { choices.decide(it, faces, confirmed) }) { decide(it, faces, confirmed) }

    /** A group becomes a person; the undo takes back the answer, not that. */
    fun answer(id: String, yes: Collection<FaceKey>, no: Collection<FaceKey>): Undoable =
        writer.locked {
            return writer.writing { writes ->
                val person = writer.own(id, writes) ?: return Undoable.NotFound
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
            itemIds
                .chunked(CHUNK)
                .flatMap { q.facesOnItems(moves.resolve(id), it).executeAsList() }
                .mapNotNull(FaceKey::parse)
        return decide(id, faces, confirmed = false)
    }

    fun newPerson(faces: Collection<FaceKey>, name: DisplayName?): String =
        writer.locked {
            val person = choices.create(faces, name)
            writer.writing { writes ->
                writes.add {
                    row(person)
                    decide(person, faces, confirmed = true)
                }
            }
            return person
        }

    /** The mirror's rows are written in one transaction, so pages see the merge whole. */
    fun merge(into: String, others: Collection<String>): Undoable =
        writer.locked {
            // Checked before anything is written, so a merge that can't be done makes no person of a group.
            val asked = others.distinct()
            if (asked.isEmpty() || into in asked || (asked + into).any { !writer.exists(it) }) return Undoable.NotFound
            return writer.writing { writes ->
                val made = Made()
                val before = Before()
                val target = writer.own(into, writes, made, before) ?: return Undoable.NotFound
                val owned = asked.map { writer.own(it, writes, made, before) ?: return Undoable.NotFound }
                val undo = choices.merge(target, owned) ?: return Undoable.NotFound
                owned.forEach { moves.add(it, target) }
                made.moved += owned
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
                done(target, undo.then(made.creations), before, made.moved)
            }
        }

    fun undo(undo: Undo) =
        writer.locked {
            choices.undo(undo.choices)
            writer.writing { writes ->
                moves.remove(undo.moved)
                writes.add { restore(undo.before) }
            }
        }

    fun ignore(face: FaceKey, ignored: Boolean) =
        writer.locked {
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
            writer.changed()
        }

    private val unfaced = HashMap<String, People_face>()
}

private fun done(person: String, undo: PersonChoices.Undo, before: Before, moved: List<String> = emptyList()) =
    Undoable.Done(person, Undo(undo, before, moved))

/** Keys per `IN` list, well under SQLite's variable limit. */
private const val CHUNK = 500
