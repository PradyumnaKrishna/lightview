// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.people

import `in`.onpy.lightview.engine.models.map
import `in`.onpy.lightview.engine.models.mbfProfile
import `in`.onpy.lightview.engine.smart.analysis.FaceQuality.Tier
import `in`.onpy.lightview.engine.smart.analysis.FakeFaces
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class FaceGroupsTest {
    private val fake = FakeFaces()

    private fun group(
        faces: List<FaceGroups.Face>,
        previous: FaceGroups.Grouping = FaceGroups.Grouping(emptyMap(), 1),
    ) = FaceGroups.group(faces, fake.lists(), fake.vectors(), mbfProfile, previous)

    private fun faces(ids: LongRange, centre: FloatArray, tier: Tier = Tier.Good) =
        ids.map {
            fake.face(it, centre)
            FaceGroups.Face(it, "photo$it", tier)
        }

    @Test
    fun `a face between two people doesn't join them`() {
        val asha = fake.person()
        val ravi = fake.person()
        fake.between(100, asha, ravi)
        val faces = faces(1L..10L, asha) + faces(11L..20L, ravi) + FaceGroups.Face(100, "photo100", Tier.Good)

        val placed = group(faces).placed

        assertNotEquals(placed.getValue(1), placed.getValue(11))
    }

    @Test
    fun `two faces of one photo are never one group`() {
        val asha = fake.person()
        fake.face(1, asha)
        fake.face(2, asha)
        val faces =
            faces(3L..8L, asha) + listOf(FaceGroups.Face(1, "same", Tier.Good), FaceGroups.Face(2, "same", Tier.Good))

        val placed = group(faces).placed

        assertNotEquals(placed[1], placed[2])
    }

    @Test
    fun `faces confirmed for two people are never one group`() {
        val asha = fake.person()
        val faces =
            faces(1L..8L, asha).map {
                when (it.id) {
                    1L -> FaceGroups.Face(it.id, it.photo, it.tier, "asha")
                    2L -> FaceGroups.Face(it.id, it.photo, it.tier, "twin")
                    else -> it
                }
            }

        val placed = group(faces).placed

        assertNotEquals(placed.getValue(1), placed.getValue(2))
    }

    @Test
    fun `a face rejected for someone is never grouped with faces confirmed for them`() {
        val asha = fake.person()
        val faces =
            faces(1L..8L, asha).map {
                when (it.id) {
                    1L -> FaceGroups.Face(it.id, it.photo, it.tier, person = "asha")
                    2L -> FaceGroups.Face(it.id, it.photo, it.tier, rejected = setOf("asha"))
                    else -> it
                }
            }

        val placed = group(faces).placed

        assertNotEquals(placed[1], placed[2])
    }

    @Test
    fun `of two fair faces of one photo, at most one joins a group`() {
        val asha = fake.person()
        fake.face(20, asha)
        fake.face(21, asha)
        val fair = listOf(20L, 21L).map { FaceGroups.Face(it, "same", Tier.Fair) }

        val placed = group(faces(1L..8L, asha) + fair).placed

        assertNotEquals(placed[20] ?: -20, placed[21] ?: -21)
    }

    @Test
    fun `a group that holds little of an earlier one doesn't take its ID`() {
        val asha = fake.person()
        val earlier = FaceGroups.Grouping((1L..8L).associateWith { 5L }, 6)
        faces(1L..8L, asha)

        val after = group(faces(8L..16L, asha), earlier)

        assertNotEquals(5L, after.placed.getValue(9))
    }

    @Test
    fun `a poor face is never grouped`() {
        val asha = fake.person()
        val faces = faces(1L..8L, asha) + faces(9L..9L, asha, Tier.Poor)

        assertNull(group(faces).placed[9])
    }

    @Test
    fun `a group keeps its ID as faces join it`() {
        val asha = fake.person()
        val before = group(faces(1L..8L, asha))

        val after = group(faces(1L..8L, asha) + faces(9L..12L, asha), before)

        assertEquals(before.placed.getValue(1), after.placed.getValue(12))
    }

    @Test
    fun `the same faces give the same groups in any order`() {
        val faces = faces(1L..8L, fake.person()) + faces(9L..16L, fake.person())

        assertEquals(group(faces), group(faces.reversed()))
    }
}
