// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.data.choices

import `in`.onpy.lightview.engine.MutableClock
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.backup.file.ChoiceLogFile
import `in`.onpy.lightview.engine.data.identity.DisplayName
import `in`.onpy.lightview.engine.data.identity.FaceBox
import `in`.onpy.lightview.engine.data.identity.FaceKey
import `in`.onpy.lightview.engine.data.identity.Fingerprint
import `in`.onpy.lightview.engine.testUser
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PersonChoicesTest {
    private val clock = MutableClock()

    private fun store() = testChoices(testUser(), TestCatalog().db, clock).also { it.syncMirror() }

    private val here = store()
    private val face1 = FaceKey(Fingerprint("a".repeat(64)), FaceBox(100, 120, 300, 380))
    private val face2 = FaceKey(Fingerprint("b".repeat(64)), FaceBox(500, 0, 700, 250))

    @Test
    fun `a named person with their faces comes back whole from another phone's log`() {
        val asha = here.people.create(listOf(face1), DisplayName.parse("Asha"))
        here.people.decide(asha, listOf(face2), confirmed = false)
        here.people.ignore(FaceKey(face2.fingerprint, FaceBox(0, 0, 10, 10)), ignored = true)

        val there = store()
        there.mergeLog((ChoiceLogFile.decode(ChoiceLogFile.encode(here.log.ops())) as ChoiceLogFile.Decoded.Valid).ops)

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
    fun `the people fields of a choices file fold as written`() {
        val asha = "11111111-1111-4111-8111-111111111111"
        val ravi = "22222222-2222-4222-8222-222222222222"
        val a = "a".repeat(64)

        fun op(n: Int, subject: String, field: String, item: String, value: String) =
            """{"id": "$n", "at": 1000, "n": $n, "origin": "o", "subject": "$subject", "field": "$field", "item": "$item", "value": "$value"}"""
        val ops =
            listOf(
                op(0, asha, "person", "", "1"),
                op(1, asha, "personName", "", "Asha"),
                op(2, asha, "personHidden", "", "1"),
                op(3, asha, "personCover", "", "$a:100,120,300,380"),
                op(4, asha, "personFace", "$a:100,120,300,380", "1"),
                op(5, asha, "personFace", "$a:500,0,700,250", "0"),
                op(6, ravi, "mergedInto", "", asha),
                op(7, a, "faceIgnored", "0,0,10,10", "1"),
            ).joinToString()

        here.mergeLog(
            (
                ChoiceLogFile.decode(
                    """{"format": "lightview-choices", "version": 6, "readVersion": 6, "ops": [$ops]}""",
                ) as ChoiceLogFile.Decoded.Valid
            ).ops,
        )

        assertEquals(
            PersonChoices.Folded(
                persons = mapOf(asha to PersonChoices.Person(asha, "Asha", hidden = true, cover = face1)),
                faces =
                    mapOf(
                        asha to
                            mapOf(
                                face1 to PersonChoices.Decision(true, 1000, 4, "4"),
                                FaceKey(face1.fingerprint, FaceBox(500, 0, 700, 250)) to
                                    PersonChoices.Decision(false, 1000, 5, "5"),
                            ),
                    ),
                merged = mapOf(ravi to asha),
                ignored = setOf(FaceKey(face1.fingerprint, FaceBox(0, 0, 10, 10))),
            ),
            here.people.folded(),
        )
    }

    @Test
    fun `a face confirmed on a person merged elsewhere counts for the person it went to`() {
        val asha = here.people.create(listOf(face1), DisplayName.parse("Asha"))
        val other = here.people.create(listOf(face2))
        val there = store()
        there.mergeLog(here.log.ops())

        here.people.merge(asha, listOf(other))
        clock.advance(Duration.ofMinutes(1))
        val late = FaceKey(face1.fingerprint, FaceBox(600, 600, 700, 700))
        there.people.decide(other, listOf(late), confirmed = true)
        here.mergeLog(there.log.ops())

        val folded = here.people.folded()
        assertEquals(asha, folded.resolve(other))
        assertEquals(true, folded.faces.getValue(other)[late]?.confirmed)
    }

    @Test
    fun `undoing a merge brings the person back as it was`() {
        val asha = here.people.create(listOf(face1), DisplayName.parse("Asha"))
        val other = here.people.create(listOf(face2), DisplayName.parse("Ravi"))
        val before = here.people.folded()

        val undo = here.people.merge(asha, listOf(other))!!
        here.people.undo(undo)

        assertEquals(before, here.people.folded())
    }

    @Test
    fun `undoing not them leaves no choice about a face grouping had placed`() {
        val asha = here.people.create(listOf(face1), DisplayName.parse("Asha"))
        val before = here.people.folded()

        val undo = here.people.answer(asha, emptyList(), listOf(face2))!!
        assertEquals(
            false,
            here.people
                .folded()
                .faces
                .getValue(asha)[face2]
                ?.confirmed,
        )
        here.people.undo(undo)

        assertEquals(before, here.people.folded())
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
