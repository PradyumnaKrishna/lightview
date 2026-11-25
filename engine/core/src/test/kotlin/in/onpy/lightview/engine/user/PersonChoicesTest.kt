// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.user

import `in`.onpy.lightview.engine.MutableClock
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.testUser
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PersonChoicesTest {
    private val clock = MutableClock()

    private fun store() = UserData(testUser(), TestCatalog().db, clock).also { it.syncMirror() }

    private val here = store()
    private val face1 = FaceKey(Fingerprint("a".repeat(64)), FaceBox(100, 120, 300, 380))
    private val face2 = FaceKey(Fingerprint("b".repeat(64)), FaceBox(500, 0, 700, 250))

    @Test
    fun `a named person with their faces comes back whole from another phone's log`() {
        val asha = here.people.create(listOf(face1), AlbumName.parse("Asha"))
        here.people.decide(asha, listOf(face2), confirmed = false)
        here.people.ignore(FaceKey(face2.fingerprint, FaceBox(0, 0, 10, 10)), ignored = true)

        val there = store()
        there.mergeLog((ChoiceLogFile.decode(ChoiceLogFile.encode(here.log())) as ChoiceLogFile.Decoded.Valid).ops)

        assertEquals(here.people.folded(), there.people.folded())
        assertEquals(
            "Asha",
            there.people
                .folded()
                .persons
                .getValue(asha)
                .name,
        )
    }

    @Test
    fun `the people fields of a choices file fold as written, whatever else changes`() {
        val a = "a".repeat(64)
        val b = "b".repeat(64)
        val asha = "11111111-1111-4111-8111-111111111111"
        val ravi = "22222222-2222-4222-8222-222222222222"

        fun op(id: Int, subject: String, field: String, item: String, value: String?) =
            """{"id": "op$id", "at": 1000, "n": $id, "origin": "o", "subject": "$subject", "field": "$field", """ +
                """"item": "$item", "value": ${value?.let { "\"$it\"" }}}"""
        val ops =
            listOf(
                op(1, asha, "person", "", "1"),
                op(2, asha, "personName", "", "Asha"),
                op(3, asha, "personHidden", "", "1"),
                op(4, asha, "personCover", "", "$a:100,120,300,380"),
                op(5, asha, "personFace", "$a:100,120,300,380", "1"),
                op(6, asha, "personFace", "$b:500,0,700,250", "0"),
                op(7, ravi, "person", "", "0"),
                op(8, ravi, "mergedInto", "", asha),
                op(9, b, "faceIgnored", "0,0,10,10", "1"),
            )
        val file =
            """{"format": "lightview-choices", "version": ${ChoiceLogFile.VERSION}, """ +
                """"readVersion": ${ChoiceLogFile.READ_VERSION}, "ops": [${ops.joinToString()}]}"""

        here.mergeLog((ChoiceLogFile.decode(file) as ChoiceLogFile.Decoded.Valid).ops)

        val folded = here.people.folded()
        assertEquals(
            PersonChoices.Person(asha, "Asha", hidden = true, cover = face1),
            folded.persons.getValue(asha),
        )
        assertEquals(setOf(ravi), folded.merged.keys)
        assertEquals(asha, folded.merged.getValue(ravi))
        assertEquals(mapOf(face1 to true, face2 to false), folded.faces.getValue(asha).mapValues { it.value.confirmed })
        assertEquals(setOf(FaceKey(face2.fingerprint, FaceBox(0, 0, 10, 10))), folded.ignored)
    }

    @Test
    fun `a face confirmed on a person merged elsewhere counts for the person it went to`() {
        val asha = here.people.create(listOf(face1), AlbumName.parse("Asha"))
        val other = here.people.create(listOf(face2))
        val there = store()
        there.mergeLog(here.log())

        here.people.merge(asha, listOf(other))
        clock.advance(Duration.ofMinutes(1))
        val late = FaceKey(face1.fingerprint, FaceBox(600, 600, 700, 700))
        there.people.decide(other, listOf(late), confirmed = true)
        here.mergeLog(there.log())

        val folded = here.people.folded()
        assertEquals(asha, folded.resolve(other))
        assertEquals(true, folded.faces.getValue(other)[late]?.confirmed)
    }

    @Test
    fun `undoing a merge brings the person back as it was`() {
        val asha = here.people.create(listOf(face1), AlbumName.parse("Asha"))
        val other = here.people.create(listOf(face2), AlbumName.parse("Ravi"))
        val before = here.people.folded()

        val undo = here.people.merge(asha, listOf(other))!!
        here.people.undo(undo)

        assertEquals(before, here.people.folded())
    }

    @Test
    fun `a merge of two named people keeps the name the user chose`() {
        val asha = here.people.create(listOf(face1), AlbumName.parse("Asha"))
        val other = here.people.create(listOf(face2), AlbumName.parse("Ravi"))

        here.people.merge(asha, listOf(other), AlbumName.parse("Ravi"))

        assertEquals(
            "Ravi",
            here.people
                .folded()
                .persons
                .getValue(asha)
                .name,
        )
    }

    @Test
    fun `a merge into a person that does not exist writes nothing`() {
        val other = here.people.create(listOf(face2))

        assertNull(here.people.merge("00000000-0000-0000-0000-000000000000", listOf(other)))
        assertEquals(
            setOf(other),
            here.people
                .folded()
                .persons.keys,
        )
    }
}
