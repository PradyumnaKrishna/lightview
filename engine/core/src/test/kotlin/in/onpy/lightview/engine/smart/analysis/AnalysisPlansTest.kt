// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.analysis

import `in`.onpy.lightview.engine.models.Component
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class AnalysisPlansTest {
    private val plans = AnalysisPlans.RELEASE

    private fun Plan.described(): List<String> =
        passes.map { pass ->
            "${pass.id.value} ${pass.rank} v${pass.version} ${pass.models.map { it.name }}"
        } + "comparer ${comparer?.name}" + "query ${query?.models?.map { it.name }}"

    @Test
    fun `each component keeps its plan`() {
        val faces = Analysis.FACES_VERSION
        assertEquals(
            mapOf(
                Component.People to
                    listOf(
                        "faces 10 v$faces [face_detector, face_recognizer]",
                        "comparer face_recognizer",
                        "query null",
                    ),
                Component.PhotoSearch to
                    listOf(
                        "image 15 v${Analysis.IMAGE_VERSION} [image_encoder]",
                        "comparer null",
                        "query [text_encoder, tokenizer]",
                    ),
            ),
            Component.entries.associateWith { plans.plan(it).described() },
        )
    }

    @Test
    fun `each release comparer uses the default profile`() {
        val comparer = checkNotNull(plans.plan(Component.People).comparer)

        assertEquals("face_recognizer", comparer.name)
        assertSame(FaceProfile.DEFAULT, plans.profileOf(comparer.key))
    }
}
