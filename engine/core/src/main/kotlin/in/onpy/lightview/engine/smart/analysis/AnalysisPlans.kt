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
    }

    val components: List<Component> = plans.map { it.component }.distinct()

    fun packFor(component: Component): ModelPack {
        val first = plan(component).passes.first()
        return catalog.packs.single { pack -> pack.models.containsAll(first.models) }
    }

    fun packsFor(component: Component): List<ModelPack> =
        plan(component)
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

    @Suppress("UNUSED_PARAMETER")
    fun profileOf(comparer: ModelKey): FaceProfile = FaceProfile.DEFAULT

    fun plan(component: Component): Plan = plans.single { it.component == component }

    fun kindOf(component: Component): AnalysisKind = plan(component).passes.first().kind

    companion object {
        val RELEASE: AnalysisPlans = release(ModelCatalog.RELEASE)

        private fun release(catalog: ModelCatalog): AnalysisPlans {
            val detector = catalog.model(Role.FaceDetector)
            val comparer = catalog.model(Role.FaceEmbedder)
            val encoder = catalog.model(Role.ImageEncoder)
            val query = Query(catalog.model(Role.TextEncoder), catalog.model(Role.Tokenizer))
            val faces = Pass.Find(PassId.Faces, 10, Analysis.FACES_VERSION, detector, comparer)
            val plans =
                listOf(
                    Plan(Component.People, listOf(faces), comparer),
                    // After People's pass.
                    Plan(
                        Component.PhotoSearch,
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
