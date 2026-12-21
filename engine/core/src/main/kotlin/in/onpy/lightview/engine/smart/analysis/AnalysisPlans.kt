// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.analysis

import `in`.onpy.lightview.engine.models.AnalysisKind
import `in`.onpy.lightview.engine.models.Component
import `in`.onpy.lightview.engine.models.ModelCatalog
import `in`.onpy.lightview.engine.models.ModelKey
import `in`.onpy.lightview.engine.models.ModelPack
import `in`.onpy.lightview.engine.models.Role

/** What each component runs, with the models [catalog]'s packs give. */
class AnalysisPlans(val catalog: ModelCatalog, private val plans: List<Plan>) {
    init {
        val provided = catalog.packs.flatMap { it.models }.toSet()
        plans.forEach { plan ->
            require(provided.containsAll(plan.models)) { "${plan.component}'s plan names a model no pack gives" }
        }
        provided.filter { it.role == Role.FaceEmbedder }.forEach {
            require(it.name in PROFILES) { "Face embedder ${it.name} has no profile" }
        }
    }

    val components: List<Component> = plans.map { it.component }.distinct()

    fun packFor(component: Component): ModelPack {
        val first = plan(component, PeopleMode.Standard).passes.first()
        return catalog.packs.single { pack -> pack.models.containsAll(first.models) }
    }

    fun packsFor(component: Component, mode: PeopleMode = PeopleMode.Standard): List<ModelPack> =
        plan(component, mode)
            .models
            .map(catalog::packOf)
            .distinct()

    /**
     * What words go through to be compared with [set]'s vectors: the query of the plan that encodes with
     * [set]'s model. Null for a model no plan uses any more, until its replacement's set is active.
     */
    fun queryFor(set: ImageSet): Query? =
        plans
            .firstOrNull { plan -> plan.passes.any { it is Pass.Encode && it.encoder.name == set.encoder.model } }
            ?.query

    /** By model name: a profile belongs to the network, so a file re-hosted or superseded since keeps it. */
    fun profileOf(comparer: ModelKey): FaceProfile? = PROFILES[comparer.model]

    fun plan(component: Component, mode: PeopleMode): Plan =
        plans.single { it.component == component && (it.mode == null || it.mode == mode) }

    fun kindOf(component: Component): AnalysisKind =
        PeopleMode.entries
            .map { plan(component, it).passes.first().kind }
            .distinct()
            .single()

    companion object {
        const val REFINE_GATE = 0.3f

        private val PROFILES =
            mapOf(
                ModelCatalog.ARCFACE_MBF to FaceProfile.MOBILEFACENET,
                ModelCatalog.ARCFACE_R50 to FaceProfile.ARCFACE_R50,
            )

        val RELEASE: AnalysisPlans = release(ModelCatalog.RELEASE)

        private fun release(catalog: ModelCatalog): AnalysisPlans {
            val mbf = catalog.model(ModelCatalog.ARCFACE_MBF)
            val r50 = catalog.model(ModelCatalog.ARCFACE_R50)
            val encoder = catalog.model(ModelCatalog.SIGLIP2_IMAGE)
            val query = Query(catalog.model(ModelCatalog.SIGLIP2_TEXT), catalog.model(ModelCatalog.SIGLIP2_TOKENIZER))
            val first =
                Pass.Find(
                    PassId.Faces,
                    10,
                    Analysis.FACES_VERSION,
                    catalog.model(ModelCatalog.SCRFD_500M),
                    mbf,
                    Select.Every,
                )
            val gate = Select.Gated(PassId.Faces, REFINE_GATE)

            fun refine(finder: String) =
                Pass.Find(PassId.Refine, 20, Analysis.FACES_VERSION, catalog.model(finder), mbf, gate)
            val plans =
                listOf(
                    Plan(Component.People, PeopleMode.Standard, listOf(first, refine(ModelCatalog.SCRFD_2_5G)), mbf),
                    Plan(
                        Component.People,
                        PeopleMode.MostAccurate,
                        listOf(
                            first,
                            refine(ModelCatalog.SCRFD_10G),
                            Pass.Compare(PassId.Compare, 30, Analysis.FACES_VERSION, r50),
                        ),
                        r50,
                    ),
                    // After People's first pass, before its deeper ones.
                    Plan(
                        Component.PhotoSearch,
                        null,
                        listOf(Pass.Encode(PassId.Image, 15, Analysis.IMAGE_VERSION, encoder)),
                        null,
                        query,
                    ),
                )
            return AnalysisPlans(catalog, plans)
        }
    }
}

/** Which models to offer and where they may be downloaded from: [hosts] and [schemes] bound every fetch. */
class ModelSource(val plans: AnalysisPlans, val hosts: Set<String>, val schemes: Set<String>) {
    companion object {
        val RELEASE = ModelSource(AnalysisPlans.RELEASE, ModelCatalog.HOSTS, setOf("https"))
    }
}
