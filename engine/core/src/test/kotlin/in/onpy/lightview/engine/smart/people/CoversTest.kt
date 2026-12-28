// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.people

import `in`.onpy.lightview.engine.data.choices.PersonChoices
import `in`.onpy.lightview.engine.data.identity.FaceBox
import `in`.onpy.lightview.engine.data.identity.FaceKey
import `in`.onpy.lightview.engine.data.identity.Fingerprint
import `in`.onpy.lightview.engine.smart.analysis.FaceLook
import `in`.onpy.lightview.engine.smart.analysis.FakeFaces
import `in`.onpy.lightview.engine.smart.analysis.peopleProfile
import kotlin.test.Test
import kotlin.test.assertEquals

class CoversTest {
    private val fake = FakeFaces()
    private val someone = fake.person()
    private val faces = mutableListOf<People.Face>()
    private val looks = mutableMapOf<Long, FaceLook?>()

    private val plain =
        FaceLook(
            eyes = 100f,
            light = 120f,
            sides = 0.1f,
            blown = 0f,
            grain = 1f,
            mouth = 0.83f,
            nod = 0.03f,
            roll = 0f,
            off = 0f,
            beside = 0f,
        )

    private val smiling = plain.copy(mouth = 1.05f, nod = 0.25f)

    /** Alike enough to be one person, not one shot. */
    private fun face(
        look: FaceLook? = plain,
        sharpness: Float = 500f,
        spread: Float = 0.12f,
        taken: Long = 0,
    ): People.Face {
        val id = faces.size + 1L
        fake.face(id, someone, spread)
        val key = FaceKey(Fingerprint(id.toString(16).padStart(64, '0')), FaceBox(200, 200, 400, 460))
        val quality = FakeFaces.GOOD.copy(sharpness = sharpness)
        looks[id] = look
        return People.Face(id, key, "c$id", quality, peopleProfile, taken).also { faces += it }
    }

    private fun covers(looked: Map<Long, FaceLook?> = looks) =
        Covers(
            People.assign(
                faces,
                fake.lists(),
                fake.vectors(),
                PersonChoices.Folded(emptyMap(), emptyMap(), emptyMap(), emptySet()),
                FaceGroups.Grouping(emptyMap(), 1),
                peopleProfile,
            ),
            looked,
        )

    private val People.Face.name get() = key.toString()

    private fun best(before: People.Face? = null) = covers().best(setOfNotNull(before?.name)).single()

    @Test
    fun `a smile at the camera covers a person, not a sharper face looking down`() {
        face(plain.copy(nod = 0.22f, eyes = 200f), sharpness = 900f)
        repeat(3) { face() }
        val smile = face(smiling)

        assertEquals(smile.name, best())
    }

    @Test
    fun `light is judged beside the person's own photos, so darker skin costs nothing`() {
        fun chosen(skin: Float): String {
            faces.clear()
            looks.clear()
            face(plain.copy(light = skin * 0.4f, eyes = 200f))
            repeat(3) { face(plain.copy(light = skin)) }
            face(smiling.copy(light = skin * 1.1f))
            return best()
        }

        assertEquals(chosen(skin = 150f), chosen(skin = 60f))
    }

    @Test
    fun `a cover stays while another is only a little better`() {
        val shown = face(plain.copy(mouth = 0.88f))
        face(plain.copy(mouth = 0.9f))
        repeat(3) { face() }
        assertEquals(shown.name, best(before = shown))

        val smile = face(smiling)
        assertEquals(smile.name, best(before = shown))
    }

    @Test
    fun `until its faces are looked at, a person keeps the clearest as cover`() {
        repeat(3) { face(sharpness = 60f) }
        val clearest = face(plain.copy(nod = 0.22f), sharpness = 900f)
        face(smiling, sharpness = 60f)

        assertEquals(setOf(clearest.name), covers(looked = emptyMap()).best(emptySet()))
        assertEquals(faces.size, covers(looked = emptyMap()).unseen().size)
    }

    @Test
    fun `suggestions hold one face of a burst, and those with a flaw come last`() {
        val beside = face(smiling.copy(beside = 0.3f))
        repeat(2) { face(taken = 86_400_000L * 400 * it + 1) }
        val burst = List(3) { face(smiling, spread = 0.02f, taken = 86_400_000L * 4_000 + it) }

        val suggested = covers().let { it.suggested(Who.Group(1)) { true } }

        assertEquals(1, suggested.count { it in burst })
        assertEquals(beside, suggested.last())
    }
}
