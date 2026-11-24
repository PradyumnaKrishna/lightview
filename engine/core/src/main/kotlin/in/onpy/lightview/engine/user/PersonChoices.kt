// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.user

import `in`.onpy.lightview.engine.user.UserData.Change
import `in`.onpy.lightview.engine.user.UserData.Companion.FACE_IGNORED
import `in`.onpy.lightview.engine.user.UserData.Companion.MERGED_INTO
import `in`.onpy.lightview.engine.user.UserData.Companion.OFF
import `in`.onpy.lightview.engine.user.UserData.Companion.ON
import `in`.onpy.lightview.engine.user.UserData.Companion.PERSON
import `in`.onpy.lightview.engine.user.UserData.Companion.PERSON_COVER
import `in`.onpy.lightview.engine.user.UserData.Companion.PERSON_FACE
import `in`.onpy.lightview.engine.user.UserData.Companion.PERSON_HIDDEN
import `in`.onpy.lightview.engine.user.UserData.Companion.PERSON_NAME
import `in`.onpy.lightview.engine.user.db.PeopleQueries
import java.util.UUID

/**
 * The user's choices about people, kept in the choice log ([UserData]) so they sync and are
 * backed up like albums: persons with a name, hidden or not, a cover; faces confirmed as a
 * person or rejected from one; merges; boxes that are not a face. Faces are named by
 * [FaceKey], never by a detector's row, so every choice outlives regrouping and new models.
 *
 * Owns the invariants of the choices themselves: a person exists only once made ([create]);
 * a merged person's faces and name go to the person it was merged into, and a choice that
 * arrives later for it lands there too ([Folded.resolve]). Who is in which photo is
 * `ml/People`'s: it reads [folded] and the faces analysis found.
 */
class PersonChoices internal constructor(private val data: UserData, private val rows: PeopleQueries) {
    /** [name] null until named; [cover] null for People's pick. */
    data class Person(val id: String, val name: String?, val hidden: Boolean, val cover: FaceKey?)

    /**
     * A choice on a face: [confirmed] (it is the person) or not, and when it was made, the
     * winning operation's place in the log ([at], [n], [op]): of several persons' choices
     * on one face, the newest stands.
     */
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
    }

    /**
     * What a change ([merge], [answer]) wrote, for [undo]: each key it wrote, with the value it
     * had before and the ID of the operation written there.
     */
    class Undo internal constructor(internal val keys: List<Pair<Change, String>>)

    /** Every person choice, folded. */
    fun folded(): Folded =
        data.locked {
            Folded(
                persons =
                    rows.persons().executeAsList().associate {
                        it.id to Person(it.id, it.name, it.hidden != 0L, it.cover?.let(FaceKey::parse))
                    },
                faces =
                    rows
                        .personFaces()
                        .executeAsList()
                        .mapNotNull { f ->
                            FaceKey
                                .parse(
                                    f.face,
                                )?.let { Triple(f.person_id, it, Decision(f.confirmed != 0L, f.at, f.n, f.op)) }
                        }.groupBy({ it.first }, { it.second to it.third })
                        .mapValues { it.value.toMap() },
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

    /**
     * Makes a person of [faces] (confirmed as theirs), named [name] and hidden if [hidden]:
     * how a group analysis found becomes the user's, kept by its faces so it survives
     * regrouping. Returns its ID.
     */
    fun create(faces: Collection<FaceKey>, name: AlbumName? = null, hidden: Boolean = false): String {
        val id = UUID.randomUUID().toString()
        data.writeChoices(
            listOfNotNull(
                Change(id, PERSON, value = ON),
                name?.let { Change(id, PERSON_NAME, value = it.value) },
                Change(id, PERSON_HIDDEN, value = ON).takeIf { hidden },
            ) + faces.map { Change(id, PERSON_FACE, it.toString(), ON) },
        )
        return id
    }

    /** Names person [id], or takes its name away with null. False when there is no such person. */
    fun rename(id: String, name: AlbumName?): Boolean =
        personWrite(id) { listOf(Change(id, PERSON_NAME, value = name?.value)) }

    /** Hides person [id] from People and Search, or shows them again. False when there is no such person. */
    fun setHidden(id: String, hidden: Boolean): Boolean =
        personWrite(id) { listOf(Change(id, PERSON_HIDDEN, value = if (hidden) ON else OFF)) }

    /** Makes [face] person [id]'s cover; null leaves it to People. False when there is no such person. */
    fun setCover(id: String, face: FaceKey?): Boolean =
        personWrite(id) { listOf(Change(id, PERSON_COVER, value = face?.toString())) }

    /**
     * Says [faces] are person [id] ([confirmed]) or are not: either holds over anything
     * grouping finds. False when there is no such person.
     */
    fun decide(id: String, faces: Collection<FaceKey>, confirmed: Boolean): Boolean =
        personWrite(id) { faces.map { Change(id, PERSON_FACE, it.toString(), if (confirmed) ON else OFF) } }

    /** Null, writing nothing, when there is no such person or nothing to say. */
    fun answer(id: String, yes: Collection<FaceKey>, no: Collection<FaceKey>): Undo? =
        data.locked {
            if (rows.personRow(id).executeAsOneOrNull() == null || (yes.isEmpty() && no.isEmpty())) return@locked null
            undoable(
                yes.map { Change(id, PERSON_FACE, it.toString(), ON) } +
                    no.filter { it !in yes }.map { Change(id, PERSON_FACE, it.toString(), OFF) },
            )
        }

    fun ignore(face: FaceKey, ignored: Boolean) =
        data.writeChoices(
            listOf(Change(face.fingerprint.hex, FACE_IGNORED, face.box.toString(), if (ignored) ON else OFF)),
        )

    /**
     * Merges [others] into person [into]: their confirmed and rejected faces become [into]'s
     * (where [into] has not decided that face itself), and they are gone. [into] is named
     * [name] when given, else keeps its name, else takes the first of theirs. Null, writing
     * nothing, when [into] or any of [others] is not a person, or [others] holds [into].
     */
    fun merge(into: String, others: Collection<String>, name: AlbumName? = null): Undo? =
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
                name?.value?.takeIf { it != folded.persons.getValue(into).name }
                    ?: others.firstNotNullOfOrNull { folded.persons.getValue(it).name }.takeIf {
                        name == null && folded.persons.getValue(into).name == null
                    }
            val changes =
                faces.map { (face, confirmed) ->
                    Change(into, PERSON_FACE, face.toString(), if (confirmed) ON else OFF)
                } +
                    listOfNotNull(named?.let { Change(into, PERSON_NAME, value = it) }) +
                    others.flatMap { listOf(Change(it, MERGED_INTO, value = into), Change(it, PERSON, value = OFF)) }
            undoable(changes)
        }

    /** Writes [changes], each under a new operation ID, and returns how to take them back. */
    private fun undoable(changes: List<Change>): Undo {
        val written = changes.map { it.copy(id = UUID.randomUUID().toString()) }
        val before =
            written.map {
                it.copy(
                    value = data.winning(it.subject, it.field, it.item) ?: cleared(it.field),
                    id = null,
                )
            }
        data.writeChoices(written)
        return Undo(before.zip(written.map { it.id!! }))
    }

    /**
     * Takes back a [merge] or an [answer]: each key it wrote goes back to what it was, as a
     * new choice; a key changed since (here or on another device) keeps that newer change.
     */
    fun undo(undo: Undo) =
        data.locked {
            data.writeChoices(
                undo.keys
                    .filter { (key, op) ->
                        data.winningId(key.subject, key.field, key.item) == op
                    }.map { it.first },
            )
        }

    private fun personWrite(id: String, changes: () -> List<Change>): Boolean =
        data.locked {
            if (rows.personRow(id).executeAsOneOrNull() == null) return@locked false
            data.writeChoices(changes())
            true
        }

    /** The value that means "no choice" for [field], for a key [merge] wrote that had none. */
    private fun cleared(field: String): String? = if (field == PERSON) OFF else null
}
