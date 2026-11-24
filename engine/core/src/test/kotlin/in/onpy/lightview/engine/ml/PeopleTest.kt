// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

import `in`.onpy.lightview.engine.user.FaceBox
import `in`.onpy.lightview.engine.user.FaceKey
import `in`.onpy.lightview.engine.user.Fingerprint
import `in`.onpy.lightview.engine.user.PersonChoices
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class PeopleTest {
    private val asha = "6f1c0b2e-0000-4000-8000-000000000001"
    private val ravi = "6f1c0b2e-0000-4000-8000-000000000002"

    private fun photo(i: Int) = Fingerprint(i.toString(16).padStart(64, '0'))

    private fun box(shift: Int = 0) = FaceBox(200 + shift, 200, 400 + shift, 460 - shift)

    private class Found(val fake: FakeFaces, val faces: List<People.Face>)

    private fun found(
        count: Int,
        of: (Int) -> FloatArray,
        firstId: Long = 1,
        shift: Int = 0,
        fake: FakeFaces = FakeFaces(),
        quality: (Int) -> FaceQuality = { FakeFaces.GOOD },
    ): Found {
        val faces =
            (0 until count).map { i ->
                fake.face(firstId + i, of(i))
                People.Face(firstId + i, FaceKey(photo(i), box(shift)), "c$i", quality(i))
            }
        return Found(fake, faces)
    }

    private fun assign(
        found: Found,
        chosen: PersonChoices.Folded = nobody,
        previous: FaceGroups.Grouping = FaceGroups.Grouping(emptyMap(), 1),
    ) = People.assign(found.faces, found.fake.lists(), found.fake.vectors(), chosen, previous)

    private val nobody = PersonChoices.Folded(emptyMap(), emptyMap(), emptyMap(), emptySet())

    private var stamp = 0L

    private fun decided(confirmed: Boolean) = PersonChoices.Decision(confirmed, ++stamp, 0, "op$stamp")

    private fun choices(faces: Map<String, Map<FaceKey, Boolean>>, merged: Map<String, String> = emptyMap()) =
        PersonChoices.Folded(
            listOf(asha, ravi).associateWith { PersonChoices.Person(it, null, false, null) } - merged.keys,
            faces.mapValues { (_, f) -> f.mapValues { decided(it.value) } },
            merged,
            emptySet(),
        )

    private fun People.State.personOf(photo: Fingerprint) = placed.single { it.face.key.fingerprint == photo }.person

    @Test
    fun `a named person keeps their photos after a new model finds the faces again`() {
        val fake = FakeFaces()
        val a = fake.person()
        val b = fake.person()
        val before = found(12, { if (it < 6) a else b }, fake = fake)
        val named = choices(mapOf(asha to before.faces.take(2).associate { it.key to true }))

        // New IDs, boxes moved a little, new vectors of the same people.
        val after = assign(found(12, { if (it < 6) a else b }, firstId = 100, shift = 15), named)

        assertEquals(
            (0 until 6).map(::photo).toSet(),
            after.placed
                .filter {
                    it.person == asha
                }.map { it.face.key.fingerprint }
                .toSet(),
        )
    }

    @Test
    fun `a face the user said is not someone never is, whatever grouping finds`() {
        val fake = FakeFaces()
        val c = fake.person()
        val faces = found(8, { c }, fake = fake)
        val notHer = faces.faces[3].key

        val state = assign(faces, choices(mapOf(asha to mapOf(faces.faces[0].key to true, notHer to false))))

        assertNotEquals(asha, state.personOf(notHer.fingerprint))
        assertEquals(7, state.placed.count { it.person == asha })
    }

    @Test
    fun `a merged person's older "not them" doesn't undo the newer "this is them" of the person it went to`() {
        val fake = FakeFaces()
        val c = fake.person()
        val faces = found(8, { c }, fake = fake)
        val face = faces.faces[3].key
        // Ravi rejected the face first; Asha confirmed it later; then Ravi was merged into Asha.
        val chosen = choices(mapOf(ravi to mapOf(face to false)), merged = mapOf(ravi to asha))

        val state = assign(faces, chosen.copy(faces = chosen.faces + (asha to mapOf(face to decided(true)))))

        assertEquals(asha, state.personOf(face.fingerprint))
    }

    @Test
    fun `a group holding faces confirmed for two people is split between them`() {
        val fake = FakeFaces()
        val c = fake.person()
        val faces = found(8, { c }, fake = fake)
        val chosen =
            choices(
                mapOf(asha to mapOf(faces.faces[0].key to true), ravi to mapOf(faces.faces[1].key to true)),
            )

        val state = assign(faces, chosen)

        assertEquals(asha, state.personOf(photo(0)))
        assertEquals(ravi, state.personOf(photo(1)))
    }

    @Test
    fun `a person has one face per photo unless the user said more`() {
        val fake = FakeFaces()
        val c = fake.person()
        val faces = found(8, { c }, fake = fake)
        // A second face of her in photo 0, as a mirror or a print on a wall would give.
        fake.face(50, c)
        val second = People.Face(50, FaceKey(photo(0), FaceBox(600, 200, 800, 460)), "c0", FakeFaces.FAIR)
        val chosen = choices(mapOf(asha to mapOf(faces.faces[0].key to true)))

        val state = assign(Found(fake, faces.faces + second), chosen)

        assertNull(
            state.placed
                .single { it.face.id == 50L }
                .person
                ?.takeIf { it == asha },
        )
    }

    @Test
    fun `a group nobody named keeps its ID when photos join it`() {
        val fake = FakeFaces()
        val c = fake.person()
        val first = found(8, { c }, fake = fake)
        val before = assign(first)
        val previous =
            FaceGroups.Grouping(
                before.placed.filter { it.group != null }.associate {
                    it.face.id to
                        FaceGroups.Placed(it.group!!, it.tight!!)
                },
                100,
            )
        val group = before.personOf(photo(0))!!

        fake.face(100, c)
        val older = People.Face(100, FaceKey(photo(40), box()), "c40", FakeFaces.GOOD)
        val after = assign(Found(fake, first.faces + older), previous = previous)

        assertEquals(group, after.personOf(photo(40)))
    }
}
