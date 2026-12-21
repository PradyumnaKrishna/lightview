// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.analysis

import `in`.onpy.lightview.engine.models.Component
import `in`.onpy.lightview.engine.models.ModelCatalog
import `in`.onpy.lightview.engine.models.ModelPack
import `in`.onpy.lightview.engine.models.fakeCatalog

val mbfProfile: FaceProfile =
    AnalysisPlans.RELEASE.let { plans ->
        checkNotNull(plans.plan(Component.People, PeopleMode.Standard).comparer?.let { plans.profileOf(it.key) })
    }

val AnalysisPlans.finderAddOn: ModelPack get() = catalog.packOf(catalog.model(ModelCatalog.SCRFD_2_5G))

val AnalysisPlans.comparerAddOn: ModelPack get() = catalog.packOf(catalog.model(ModelCatalog.ARCFACE_R50))

/** Photo search's second pack: its words' encoder and tokenizer. */
val AnalysisPlans.textPack: ModelPack
    get() = catalog.packOf(checkNotNull(plan(Component.PhotoSearch, PeopleMode.Standard).query).encoder)

/** People's plans differ by mode only in Most accurate's compare pass and comparer. */
fun fakePlans(
    baseUrl: String = "https://huggingface.co/fake/",
    facesVersion: Long = Analysis.FACES_VERSION,
    refineVersion: Long = facesVersion,
    imageVersion: Long = Analysis.IMAGE_VERSION,
): AnalysisPlans {
    val catalog = fakeCatalog(baseUrl)
    val comparer = catalog.model(ModelCatalog.ARCFACE_MBF)
    val second = catalog.model(ModelCatalog.ARCFACE_R50)
    val encoder = catalog.model(ModelCatalog.SIGLIP2_IMAGE)
    val query = Query(catalog.model(ModelCatalog.SIGLIP2_TEXT), catalog.model(ModelCatalog.SIGLIP2_TOKENIZER))
    val finds =
        listOf(
            Pass.Find(PassId.Faces, 10, facesVersion, catalog.model(ModelCatalog.SCRFD_500M), comparer, Select.Every),
            Pass.Find(
                PassId.Refine,
                20,
                refineVersion,
                catalog.model(ModelCatalog.SCRFD_2_5G),
                comparer,
                Select.Gated(PassId.Faces, AnalysisPlans.REFINE_GATE),
            ),
        )
    return AnalysisPlans(
        catalog,
        listOf(
            Plan(Component.People, PeopleMode.Standard, finds, comparer),
            Plan(
                Component.People,
                PeopleMode.MostAccurate,
                finds + Pass.Compare(PassId.Compare, 30, Analysis.FACES_VERSION, second),
                second,
            ),
            Plan(
                Component.PhotoSearch,
                null,
                listOf(Pass.Encode(PassId.Image, 15, imageVersion, encoder)),
                null,
                query,
            ),
        ),
    )
}
