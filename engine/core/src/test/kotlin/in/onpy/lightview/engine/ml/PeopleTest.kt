// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

import `in`.onpy.lightview.engine.MutableClock
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.testUser
import `in`.onpy.lightview.engine.user.FaceBox
import `in`.onpy.lightview.engine.user.FaceKey
import `in`.onpy.lightview.engine.user.Fingerprint
import `in`.onpy.lightview.engine.user.PersonChoices
import `in`.onpy.lightview.engine.user.UserData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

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
        spread: Float = 0.05f,
        fake: FakeFaces = FakeFaces(),
        quality: (Int) -> FaceQuality = { FakeFaces.GOOD },
    ): Found {
        val faces =
            (0 until count).map { i ->
                fake.face(firstId + i, of(i), spread)
                rated(firstId + i, FaceKey(photo(i), box(shift)), "c$i", quality(i))
            }
        return Found(fake, faces)
    }

    private fun assign(
        found: Found,
        chosen: PersonChoices.Folded = nobody,
        previous: FaceGroups.Grouping = FaceGroups.Grouping(emptyMap(), 1),
    ) = People.assign(found.faces, found.fake.lists(), found.fake.vectors(), chosen, previous, mbfProfile)

    private fun rated(id: Long, key: FaceKey, content: String, quality: FaceQuality, taken: Long = 0) =
        People.Face(id, key, content, quality, quality.tier(mbfProfile), taken)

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

    private fun People.State.personOf(photo: Fingerprint) = placed.single { it.face.key.fingerprint == photo }.who?.id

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
                    it.who?.id == asha
                }.map { it.face.key.fingerprint }
                .toSet(),
        )
    }

    @Test
    fun `every choice about people follows the faces found again with new IDs and moved boxes`() {
        val fake = FakeFaces()
        val c = fake.person()
        val user = UserData(testUser(), TestCatalog().db, MutableClock()).also { it.syncMirror() }
        user.people.makeEveryChoice(choiceFaces())
        val chosen = user.people.folded()

        val before = assign(found(12, { c }, fake = fake), chosen)
        val after = assign(found(12, { c }, firstId = 100, shift = 15, fake = fake), chosen)

        assertEquals(ChoiceCheck(found = 9), before.checkChoices())
        assertEquals(ChoiceCheck(found = 9), after.checkChoices())
        assertEquals(
            setOf("Asha" to 0L, "Ravi" to 1L),
            after.mirror.persons
                .filter { it.name != null }
                .map { checkNotNull(it.name) to it.hidden }
                .toSet(),
        )
        assertEquals(
            FaceKey(photo(0), box(15)).toString(),
            after.mirror.persons
                .single { it.name == "Asha" }
                .cover,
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
    }

    @Test
    fun `a face like one the user said is not someone isn't theirs either`() {
        val fake = FakeFaces()
        val c = fake.person()
        val faces = found(8, { c }, fake = fake)
        val notHer = fake.face(20, c, spread = 0.15f)
        fake.face(21, notHer, spread = 0.01f)
        val extra =
            listOf(20, 21).map { rated(it.toLong(), FaceKey(photo(it), box()), "c$it", FakeFaces.GOOD) }
        val chosen = choices(mapOf(asha to mapOf(faces.faces[0].key to true, extra[0].key to false)))

        val state = assign(Found(fake, faces.faces + extra), chosen)

        assertNotEquals(asha, state.personOf(photo(21)))
    }

    @Test
    fun `a confirmed face without the active comparer's vector stays its person's`() {
        val fake = FakeFaces()
        val c = fake.person()
        val faces = found(8, { c }, fake = fake)
        // Found since People switched comparer, which hasn't embedded it yet.
        val waiting = rated(30, FaceKey(photo(30), box()), "c30", FakeFaces.GOOD)
        val chosen = choices(mapOf(asha to mapOf(faces.faces[0].key to true, waiting.key to true)))

        val state = assign(Found(fake, faces.faces + waiting), chosen)

        assertEquals(asha, state.personOf(photo(30)))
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
        val second = rated(50, FaceKey(photo(0), FaceBox(600, 200, 800, 460)), "c0", FakeFaces.FAIR)
        val chosen = choices(mapOf(asha to mapOf(faces.faces[0].key to true)))

        val state = assign(Found(fake, faces.faces + second), chosen)

        assertNull(
            state.placed
                .single { it.face.id == 50L }
                .who
                ?.id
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
                before.placed.filter { it.group != null }.associate { it.face.id to it.group!! },
                100,
            )
        val group = before.personOf(photo(0))!!

        fake.face(100, c)
        val older = rated(100, FaceKey(photo(40), box()), "c40", FakeFaces.GOOD)
        val after = assign(Found(fake, first.faces + older), previous = previous)

        assertEquals(group, after.personOf(photo(40)))
    }

    @Test
    fun `someone photographed over the years looks most like the faces of the age nearest`() {
        val fake = FakeFaces()
        val young = fake.person()
        val old = fake.person()
        val between = fake.between(0, young, old)
        // Asha: six faces in 2010, six in 2020; Ravi: faces like her on average.
        val hers =
            (0 until 12).map { i ->
                fake.face(1L + i, if (i < 6) young else old)
                rated(
                    1L + i,
                    FaceKey(photo(i), box()),
                    "c$i",
                    FakeFaces.GOOD,
                    taken =
                        if (i <
                            6
                        ) {
                            Y2010
                        } else {
                            Y2020
                        },
                )
            }
        val his =
            (20 until 26).map { i ->
                fake.face(i.toLong(), between)
                rated(i.toLong(), FaceKey(photo(i), box()), "c$i", FakeFaces.GOOD, taken = Y2020)
            }
        fake.face(40, old)
        val chosen =
            choices(mapOf(asha to hers.associate { it.key to true }, ravi to his.associate { it.key to true }))
        val face = rated(40, FaceKey(photo(40), box()), "c40", FakeFaces.GOOD, taken = Y2020)

        val state = assign(Found(fake, hers + his + face), chosen)

        val at = state.vectors.indexOf(40)
        assertTrue(state.likeness(at, Who.Person(asha)) > state.likeness(at, Who.Person(ravi)))
    }

    @Test
    fun `a group refused for someone isn't suggested again as it grows`() {
        val fake = FakeFaces()
        val a = fake.person()
        val b = fake.person()
        val faces = found(16, { if (it < 8) a else b }, fake = fake)
        val shown =
            faces.faces
                .drop(8)
                .take(3)
                .map { it.key }
        val chosen =
            choices(mapOf(asha to (faces.faces.take(8).associate { it.key to true } + shown.associateWith { false })))

        val grown =
            Found(
                fake,
                faces.faces +
                    (30 until 40).map { i ->
                        fake.face(100L + i, b)
                        rated(100L + i, FaceKey(photo(i), box()), "c$i", FakeFaces.GOOD)
                    },
            )
        val state = assign(grown, chosen)

        assertEquals(
            emptyList(),
            state.suggest(asha, mbfProfile.copy(suggestFloor = -1f)).filter { !it.person },
        )
    }

    @Test
    fun `two people who look alike are suggested as one, and a yes is a merge`() {
        val fake = FakeFaces()
        val c = fake.person()
        val faces = found(12, { c }, fake = fake)
        val chosen =
            choices(
                mapOf(
                    asha to faces.faces.take(6).associate { it.key to true },
                    ravi to faces.faces.drop(6).associate { it.key to true },
                ),
            )

        val state = assign(faces, chosen)

        val suggestion = state.suggest(asha, mbfProfile).first()
        assertEquals(ravi, suggestion.group)
        assertTrue(suggestion.person)
    }

    private val cleo = "6f1c0b2e-0000-4000-8000-000000000003"

    private fun named(
        fake: FakeFaces,
        count: Int,
        vararg lives: Pair<String, FloatArray>,
    ): Pair<Found, PersonChoices.Folded> {
        val faces = found(count, { lives[it % lives.size].second }, fake = fake, spread = 0f)
        val chosen =
            PersonChoices.Folded(
                lives.associate { (id, _) -> id to PersonChoices.Person(id, "Name", false, null) },
                lives.indices.associate { p ->
                    lives[p].first to
                        faces.faces
                            .filterIndexed { i, _ -> i % lives.size == p }
                            .associate { it.key to decided(true) }
                },
                emptyMap(),
                emptySet(),
            )
        return faces to chosen
    }

    private fun axis(i: Int, size: Float = 1f) = FloatArray(FakeFaces.DIMENSION).also { it[i] = size }

    private fun plus(a: FloatArray, b: FloatArray) = FloatArray(a.size) { a[it] + b[it] }

    private fun grown(base: Found, firstPhoto: Int, count: Int, at: FloatArray): Found =
        Found(
            base.fake,
            base.faces +
                (0 until count).map { i ->
                    val id = 1000L + firstPhoto + i
                    base.fake.face(id, at, spread = 0f)
                    rated(id, FaceKey(photo(firstPhoto + i), box()), "g${firstPhoto + i}", FakeFaces.GOOD)
                },
        )

    @Test
    fun `questions put the group that would place most faces first, whoever it is for`() {
        val fake = FakeFaces()
        val (base, chosen) = named(fake, 12, asha to axis(0), cleo to axis(1))
        val small = grown(base, 50, 6, plus(axis(0), axis(2, 2f)))
        val both = grown(small, 70, 9, plus(axis(1), axis(3, 2f)))

        val questions = assign(both, chosen).questions(mbfProfile)

        assertEquals(listOf(cleo, asha), questions.map { it.person })
        assertEquals(listOf(9, 6), questions.map { it.suggestion.places })
    }

    @Test
    fun `a group suggested to two people is asked once, of the one it is likelier to be`() {
        val fake = FakeFaces()
        val (base, chosen) = named(fake, 12, asha to axis(0), ravi to axis(1))
        val state = assign(grown(base, 50, 6, plus(plus(axis(0, 0.85f), axis(1, 0.8f)), axis(2, 1.6f))), chosen)

        val questions = state.questions(mbfProfile)

        val likelier = listOf(asha, ravi).maxBy { state.suggest(it, mbfProfile).single().score }
        assertEquals(listOf(likelier), questions.map { it.person })
    }

    @Test
    fun `questions tied on faces and score are the same whoever is listed first`() {
        val fake = FakeFaces()
        val (base, chosen) = named(fake, 12, ravi to axis(0), asha to axis(1))
        val tied = grown(base, 50, 6, plus(plus(axis(0), axis(1)), axis(2, 1.8f)))

        val questions = assign(tied, chosen).questions(mbfProfile)

        assertEquals(listOf(asha), questions.map { it.person })
    }

    private companion object {
        const val Y2010 = 1_262_304_000_000L
        const val Y2020 = 1_577_836_800_000L
    }
}
