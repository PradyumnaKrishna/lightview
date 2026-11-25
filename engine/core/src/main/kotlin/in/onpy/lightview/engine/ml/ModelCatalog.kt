// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

import `in`.onpy.lightview.engine.ml.ModelPack.Contract
import `in`.onpy.lightview.engine.ml.ModelPack.Download
import `in`.onpy.lightview.engine.ml.ModelPack.Licence
import `in`.onpy.lightview.engine.ml.ModelPack.Model

/**
 * The packs this release offers, one per [Component]: the only model files Light View
 * ever downloads, each from its publisher's own host at a pinned URL and SHA-256, used as
 * published.
 *
 * Tests pass their own packs to [Models] and the fetcher; nothing else names a URL.
 */
class ModelCatalog(val packs: List<ModelPack>) {
    init {
        require(packs.map { it.component }.toSet().size == packs.size) { "One pack per component" }
    }

    /** The pack [component] installs now. */
    fun packFor(component: Component): ModelPack = packs.single { it.component == component }

    companion object {
        /**
         * `w600k_mbf`'s thresholds, measured with `det_500m` on public portraits and made-up group
         * photos. Bars: Good is where faces are told
         * apart 95% of the time, Poor under 60%; a yaw of 1 keeps profiles Fair. Rules: no setting
         * grouped two unrelated people; join decides how often look-alike relatives share a group
         * (twins in 10 of 49 test libraries, none from join 0.63), the user's middle way.
         */
        private val MOBILEFACENET =
            FaceProfile(
                bars =
                    FaceQuality.Bars(
                        good =
                            FaceQuality.Bar(
                                size = 40,
                                score = 0.75f,
                                sharpness = 40f,
                                yaw = 0.5f,
                                pitch = 0.3f,
                                norm = 22f,
                            ),
                        poor =
                            FaceQuality.Bar(
                                size = 24,
                                score = 0.6f,
                                sharpness = 10f,
                                yaw = 1f,
                                pitch = 0.45f,
                                norm = 18f,
                            ),
                    ),
                rules =
                    FaceGroups.Rules(
                        link = 0.55f,
                        shared = 4,
                        join = 0.50f,
                        width = 0.35f,
                        widthShare = 0.95f,
                        fairMargin = 0.05f,
                        fairLead = 0.05f,
                    ),
                vote = Vote(k = 5, min = 3, floor = 0.45f, fair = 0.05f),
                lead = 0.05f,
                suggestFloor = 0.35f,
                sameFloor = 0.45f,
            )

        /** The release's own catalog. */
        val RELEASE = ModelCatalog(listOf(people(), photoSearch()))

        /** Redirects included. */
        val HOSTS: Set<String> = setOf("github.com", "githubusercontent.com", "huggingface.co", "hf.co")

        private fun people() =
            ModelPack(
                id = "insightface-buffalo-sc",
                version = 1,
                component = Component.People,
                downloads =
                    listOf(
                        Download.Zip(
                            url = "https://github.com/deepinsight/insightface/releases/download/v0.7/buffalo_sc.zip",
                            sha256 = "57d31b56b6ffa911c8a73cfc1707c73cab76efe7f13b675a05223bf42de47c72",
                            bytes = 14_969_382,
                            holds = listOf("det_500m.onnx", "w600k_mbf.onnx"),
                        ),
                    ),
                models =
                    listOf(
                        Model(
                            Role.FaceDetector,
                            "det_500m.onnx",
                            "5e4447f50245bbd7966bd6c0fa52938c61474a04ec7def48753668a9d8b4ea3a",
                            2_524_817,
                            // Scores, boxes, then keypoints, each for strides 8, 16 and 32.
                            Contract(
                                "input.1",
                                640,
                                640,
                                127.5f,
                                128f,
                                listOf("443", "468", "493", "446", "471", "496", "449", "474", "499"),
                                0,
                            ),
                        ),
                        Model(
                            Role.FaceEmbedder,
                            "w600k_mbf.onnx",
                            "9cc6e4a75f0e2bf0b1aed94578f144d15175f357bdc05e815e5c4a02b319eb4f",
                            13_616_099,
                            Contract("input.1", 112, 112, 127.5f, 127.5f, listOf("516"), 512),
                            MOBILEFACENET,
                        ),
                    ),
                licence =
                    Licence(
                        name = "InsightFace: non-commercial research only",
                        url = "https://github.com/deepinsight/insightface#license",
                        text =
                            "The training data containing the annotation (and the models trained with these " +
                                "data) are available for non-commercial research purposes only.",
                        needsConsent = true,
                    ),
            )

        /**
         * Google's SigLIP B/16-224 image half, as Xenova's int8 ONNX file on Hugging Face at a
         * pinned revision. The text half joins as a new pack version with free-text search.
         */
        private fun photoSearch() =
            ModelPack(
                id = "xenova-siglip-b16-224",
                version = 1,
                component = Component.PhotoSearch,
                downloads =
                    listOf(
                        Download.File(
                            url =
                                "https://huggingface.co/Xenova/siglip-base-patch16-224/resolve/" +
                                    "4649052661e53c7000355844105f8a1792088239/onnx/vision_model_int8.onnx",
                            sha256 = SIGLIP_IMAGE_SHA256,
                            bytes = 94_098_316,
                            file = "vision_model_int8.onnx",
                        ),
                    ),
                models =
                    listOf(
                        Model(
                            Role.ImageEncoder,
                            "vision_model_int8.onnx",
                            SIGLIP_IMAGE_SHA256,
                            94_098_316,
                            Contract("pixel_values", 224, 224, 127.5f, 127.5f, listOf("pooler_output"), 768),
                        ),
                    ),
                licence =
                    Licence(
                        name = "Apache License 2.0",
                        url = "https://www.apache.org/licenses/LICENSE-2.0",
                        text =
                            "SigLIP by Google, converted to ONNX by Xenova. Licensed under the Apache License, " +
                                "Version 2.0.",
                        needsConsent = false,
                    ),
            )

        private const val SIGLIP_IMAGE_SHA256 = "6d00762fcb4aef9bdee1b886fcccc7df466f9eae321e180f97d88e24fa13ac72"
    }
}
