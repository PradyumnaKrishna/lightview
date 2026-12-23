// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.analysis

import `in`.onpy.lightview.engine.models.Component
import `in`.onpy.lightview.engine.models.ModelPack
import `in`.onpy.lightview.engine.models.Role
import `in`.onpy.lightview.engine.models.fakeCatalog

val peopleProfile: FaceProfile = FaceProfile.DEFAULT

/** Photo search's second pack: its words' encoder and tokenizer. */
val AnalysisPlans.textPack: ModelPack
    get() = catalog.packOf(checkNotNull(plan(Component.PhotoSearch).query).encoder)

fun fakePlans(
    baseUrl: String = "https://huggingface.co/fake/",
    facesVersion: Long = Analysis.FACES_VERSION,
    imageVersion: Long = Analysis.IMAGE_VERSION,
): AnalysisPlans {
    val catalog = fakeCatalog(baseUrl)
    val finder = catalog.model(Role.FaceDetector)
    val comparer = catalog.model(Role.FaceEmbedder)
    val encoder = catalog.model(Role.ImageEncoder)
    val query = Query(catalog.model(Role.TextEncoder), catalog.model(Role.Tokenizer))
    val faces = Pass.Find(PassId.Faces, 10, facesVersion, finder, comparer)
    return AnalysisPlans(
        catalog,
        listOf(
            Plan(Component.People, listOf(faces), comparer),
            Plan(
                Component.PhotoSearch,
                listOf(Pass.Encode(PassId.Image, 15, imageVersion, encoder)),
                null,
                query,
            ),
        ),
    )
}
