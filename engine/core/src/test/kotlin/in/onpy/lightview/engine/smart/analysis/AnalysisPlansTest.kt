// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.analysis

import `in`.onpy.lightview.engine.models.Component
import `in`.onpy.lightview.engine.models.ModelCatalog
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class AnalysisPlansTest {
    private val plans = AnalysisPlans.RELEASE

    private fun Plan.described(): List<String> =
        passes.map { pass ->
            "${pass.id.value} ${pass.rank} v${pass.version} ${pass.models.map { it.name }} ${pass.select}"
        } + "comparer ${comparer?.name}" + "query ${query?.models?.map { it.name }}"

    @Test
    fun `each component keeps its plan in every mode`() {
        val faces = Analysis.FACES_VERSION
        val first = "faces 10 v$faces [scrfd-500m, arcface-mbf] Every"
        val gate = "Gated(after=Faces, gate=0.3)"
        val photoSearch =
            listOf(
                "image 15 v${Analysis.IMAGE_VERSION} [siglip2-b16-image] Every",
                "comparer null",
                "query [siglip2-b16-text, siglip2-tokenizer]",
            )

        assertEquals(
            mapOf(
                (Component.People to PeopleMode.Standard) to
                    listOf(
                        first,
                        "faces.refine 20 v$faces [scrfd-2.5g, arcface-mbf] $gate",
                        "comparer arcface-mbf",
                        "query null",
                    ),
                (Component.People to PeopleMode.MostAccurate) to
                    listOf(
                        first,
                        "faces.refine 20 v$faces [scrfd-10g, arcface-mbf] $gate",
                        "faces.compare 30 v$faces [arcface-r50] WithFaces",
                        "comparer arcface-r50",
                        "query null",
                    ),
                (Component.PhotoSearch to PeopleMode.Standard) to photoSearch,
                (Component.PhotoSearch to PeopleMode.MostAccurate) to photoSearch,
            ),
            Component.entries
                .flatMap { c -> PeopleMode.entries.map { c to it } }
                .associateWith { (c, mode) -> plans.plan(c, mode).described() },
        )
    }

    @Test
    fun `each release comparer keeps its profile`() {
        val comparers = PeopleMode.entries.map { checkNotNull(plans.plan(Component.People, it).comparer) }

        assertEquals(listOf(ModelCatalog.ARCFACE_MBF, ModelCatalog.ARCFACE_R50), comparers.map { it.name })
        assertSame(FaceProfile.MOBILEFACENET, plans.profileOf(comparers[0].key))
        assertSame(FaceProfile.ARCFACE_R50, plans.profileOf(comparers[1].key))
    }
}
