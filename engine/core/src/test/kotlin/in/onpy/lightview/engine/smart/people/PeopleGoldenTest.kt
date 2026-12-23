// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.people

import `in`.onpy.lightview.engine.data.choices.PersonChoices
import `in`.onpy.lightview.engine.data.identity.FaceBox
import `in`.onpy.lightview.engine.data.identity.FaceKey
import `in`.onpy.lightview.engine.data.identity.Fingerprint
import `in`.onpy.lightview.engine.smart.analysis.FaceQuality
import `in`.onpy.lightview.engine.smart.analysis.FakeFaces
import `in`.onpy.lightview.engine.smart.analysis.peopleProfile
import java.io.File
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A refactor must leave the listing as it is; a deliberate change rewrites it with
 * `GOLDEN_UPDATE=1 ./gradlew :engine:core:test --tests '*PeopleGoldenTest*'` and is reviewed.
 */
class PeopleGoldenTest {
    private val asha = "6f1c0b2e-0000-4000-8000-000000000001"
    private val ravi = "6f1c0b2e-0000-4000-8000-000000000002"
    private val mira = "6f1c0b2e-0000-4000-8000-000000000003"

    private class Library(val fake: FakeFaces) {
        val faces = mutableListOf<People.Face>()

        val of = mutableMapOf<Int, MutableList<Long>>()
    }

    private fun library(): Library {
        val lib = Library(FakeFaces(seed = 11))
        val random = Random(5)
        val people = List(20) { lib.fake.person() }
        var id = 0L
        var photo = 0

        fun add(centre: FloatArray, person: Int, photoIndex: Int, slot: Int, spread: Float) {
            val quality =
                when (random.nextInt(10)) {
                    0 -> FakeFaces.POOR
                    1, 2 -> FakeFaces.FAIR
                    else -> FakeFaces.GOOD
                }
            lib.fake.face(++id, centre, spread)
            lib.faces += face(id, photoIndex, slot, quality)
            lib.of.getOrPut(person) { mutableListOf() } += id
        }
        people.forEachIndexed { p, centre ->
            val spread = if (p % 5 == 0) 0.25f else 0.06f + 0.02f * (p % 3)
            repeat(4 + random.nextInt(11)) {
                val at = photo++
                add(centre, p, at, 0, spread)
                val other = (p + 1 + random.nextInt(19)) % 20
                if (random.nextInt(5) == 0) add(people[other], other, at, 1, 0.08f)
            }
        }
        // Person 1 years earlier: alike, but a group of their own.
        val elsewhere = lib.fake.person()
        val younger = FloatArray(FakeFaces.DIMENSION) { 0.35f * people[1][it] + 0.65f * elsewhere[it] }
        repeat(8) { add(younger, 100, photo++, 0, 0.05f) }
        // Faces between two people: what must never join them.
        repeat(6) {
            lib.fake.between(++id, people[it], people[it + 1])
            lib.faces += face(id, photo++, 0, FakeFaces.GOOD)
        }
        return lib
    }

    private fun face(id: Long, photo: Int, slot: Int, quality: FaceQuality) =
        People.Face(
            id,
            FaceKey(
                Fingerprint(photo.toString(16).padStart(64, '0')),
                FaceBox(100 + 300 * slot, 100, 300 + 300 * slot, 360),
            ),
            "c$photo",
            quality,
            peopleProfile,
            taken = photo * 86_400_000L,
        )

    private fun choices(lib: Library): PersonChoices.Folded {
        var n = 0L

        fun decided(yes: Boolean) = PersonChoices.Decision(yes, ++n, 0, "op$n")

        fun faces(person: Int, vararg at: Int) =
            at.map { i -> lib.faces.first { it.id == lib.of.getValue(person)[i] }.key }
        val persons = listOf(asha, ravi).associateWith { PersonChoices.Person(it, null, false, null) }
        return PersonChoices.Folded(
            persons,
            mapOf(
                // One of person 2's faces is Asha too: grouping keeps it from Ravi's.
                asha to
                    (faces(1, 0, 1) + faces(2, 3)).associateWith { decided(true) } +
                    faces(1, 2).associateWith { decided(false) },
                ravi to faces(2, 0, 1, 2).associateWith { decided(true) },
                mira to faces(3, 0).associateWith { decided(true) } + faces(3, 1, 2).associateWith { decided(false) },
            ),
            mapOf(mira to ravi),
            emptySet(),
        )
    }

    private fun listing(state: People.State): List<String> =
        state.placed.sortedBy { it.face.id }.map {
            "face ${it.face.id} ${it.who?.id ?: "-"} ${it.how?.dbValue ?: "-"} g${it.group ?: "-"}"
        } +
            state.mirror.persons
                .sortedBy { it.id }
                .map { "person ${it.id} cover ${it.cover ?: "-"}" } +
            state.mirror.faces.groupingBy { it.person_id ?: "-" }.eachCount().toSortedMap().map { (p, n) ->
                "mirror $p $n"
            } +
            listOf(asha, ravi).flatMap { p ->
                state.suggest(p).map { s ->
                    "suggest $p ${s.group} ${s.faces.size} ${"%.3f".format(s.score)}"
                }
            }

    @Test
    fun `a library and its regroup after more photos land as kept`() {
        val lib = library()
        val chosen = choices(lib)
        val first =
            People.assign(
                lib.faces,
                lib.fake.lists(),
                lib.fake.vectors(),
                chosen,
                FaceGroups.Grouping(emptyMap(), 1),
                peopleProfile,
            )

        // More photos arrive, each like one already there; groups keep their IDs.
        val random = Random(9)
        val more = lib.faces.size
        repeat(30) {
            val near = lib.faces[random.nextInt(more)]
            val vectors = lib.fake.vectors()
            val centre = FloatArray(vectors.dimension).also { c -> vectors.addTo(c, vectors.indexOf(near.id)) }
            lib.fake.face(10_000L + it, centre, 0.03f)
            lib.faces += face(10_000L + it, 5_000 + it, 0, FakeFaces.GOOD)
        }
        val second =
            People.assign(
                lib.faces,
                lib.fake.lists(),
                lib.fake.vectors(),
                chosen,
                first.grouping,
                peopleProfile,
            )

        val actual = listOf("# first") + listing(first) + listOf("# after 30 more") + listing(second)
        val golden = File("src/test/resources/people/golden.txt")
        if (System.getenv("GOLDEN_UPDATE") == "1") {
            golden.parentFile.mkdirs()
            golden.writeText(actual.joinToString("\n", postfix = "\n"))
        }
        assertEquals(golden.readLines(), actual)
    }
}
