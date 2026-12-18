// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.models

import `in`.onpy.lightview.engine.models.ModelPack.Contract
import `in`.onpy.lightview.engine.models.ModelPack.Download
import `in`.onpy.lightview.engine.models.ModelPack.Licence
import `in`.onpy.lightview.engine.smart.analysis.Analysis
import `in`.onpy.lightview.engine.smart.analysis.FaceProfile
import `in`.onpy.lightview.engine.smart.analysis.FaceQuality
import `in`.onpy.lightview.engine.smart.analysis.ImageSet
import `in`.onpy.lightview.engine.smart.analysis.Pass
import `in`.onpy.lightview.engine.smart.analysis.PassId
import `in`.onpy.lightview.engine.smart.analysis.PeopleMode
import `in`.onpy.lightview.engine.smart.analysis.Plan
import `in`.onpy.lightview.engine.smart.analysis.Query
import `in`.onpy.lightview.engine.smart.analysis.Select
import `in`.onpy.lightview.engine.smart.people.FaceGroups
import `in`.onpy.lightview.engine.smart.people.Vote

/**
 * The only model files Light View ever downloads, each from its publisher's own host at a pinned URL and SHA-256.
 */
class ModelCatalog(val packs: List<ModelPack>, private val plans: List<Plan>) {
    init {
        require(packs.map { it.id }.toSet().size == packs.size) { "A pack id is used once" }
        val provided = packs.flatMap { it.models }.toSet()
        plans.forEach { plan ->
            require(provided.containsAll(plan.models)) { "${plan.component}'s plan names a model no pack gives" }
        }
    }

    val components: List<Component> = plans.map { it.component }.distinct()

    fun packFor(component: Component): ModelPack {
        val first = plan(component, PeopleMode.Standard).passes.first()
        return packs.single { pack -> pack.models.containsAll(first.models) }
    }

    fun packsFor(component: Component, mode: PeopleMode = PeopleMode.Standard): List<ModelPack> =
        plan(component, mode)
            .models
            .map(::packOf)
            .distinct()

    fun packOf(model: Model): ModelPack = packs.first { model in it.models }

    /**
     * What words go through to be compared with [set]'s vectors: the query of the plan that encodes with
     * [set]'s model. Null for a model no plan uses any more, until its replacement's set is active.
     */
    fun queryFor(set: ImageSet): Query? =
        plans
            .firstOrNull { plan -> plan.passes.any { it is Pass.Encode && it.encoder.name == set.encoder.model } }
            ?.query

    /** By model name: a profile belongs to the network, so a file re-hosted or superseded since keeps it. */
    fun profileOf(comparer: ModelKey): FaceProfile? =
        packs.firstNotNullOfOrNull { pack ->
            pack.models.firstOrNull { it.name == comparer.model }?.profile
        }

    fun plan(component: Component, mode: PeopleMode): Plan =
        plans.single { it.component == component && (it.mode == null || it.mode == mode) }

    fun kindOf(component: Component): AnalysisKind =
        PeopleMode.entries
            .map { plan(component, it).passes.first().kind }
            .distinct()
            .single()

    companion object {
        /**
         * `w600k_mbf`'s thresholds, measured with `det_500m` on public portraits and made-up group
         * photos. Bars: Good is where faces are told apart 95% of the time, Poor under 60%; a yaw
         * of 1 keeps profiles Fair. Rules: no setting grouped two unrelated people; join decides
         * how often look-alike relatives share a group (twins in 10 of 49 test libraries at 0.50,
         * a middle way).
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
                coverNorm = 17f..25f,
            )

        /**
         * `w600k_r50`'s middle setting: its cosines run higher than MobileFaceNet's, so the norm
         * Good bar, link, join and the vote floor move up; its norms are lower, and telling faces
         * apart levels off from 21.
         */
        private val ARCFACE_R50 =
            MOBILEFACENET.copy(
                bars = MOBILEFACENET.bars.copy(good = MOBILEFACENET.bars.good.copy(norm = 19f)),
                rules = MOBILEFACENET.rules.copy(link = 0.60f, join = 0.54f),
                vote = MOBILEFACENET.vote.copy(floor = 0.55f),
                coverNorm = 17f..21f,
            )

        private const val MB = 1L shl 20

        // PSS a session adds, measured on a low-end tablet: det_500m 58, det_2.5g 47, mbf 41 with up
        // to 4 faces and 93 with a batch of 16 (PassRunner's EMBED_BATCH); r50 about 460 MB on the
        // CPU. SigLIP 2's image tower, on a mid-range phone: 485 MB resident on LiteRT's GPU, 563 on
        // its CPU, the fallback; which one opens isn't known until it does.
        private const val SCRFD_500M_BYTES = 70 * MB
        private const val SCRFD_2_5G_BYTES = 60 * MB
        private const val SCRFD_10G_BYTES = 125 * MB
        private const val MBF_BYTES = 100 * MB
        private const val R50_BYTES = 460 * MB
        private const val SIGLIP2_BYTES = 565 * MB

        // SigLIP 2's text tower: about 410 MB resident on ONNX Runtime's CPU. The tokenizer's 256,000
        // pieces take about 40 MB of heap (estimated).
        private const val SIGLIP2_TEXT_BYTES = 410 * MB
        private const val TOKENIZER_BYTES = 40 * MB

        const val REFINE_GATE = 0.3f

        private fun release(): ModelCatalog {
            val packs = listOf(people(), scrfd25g(), scrfd10g(), arcfaceR50(), photoSearch(), photoSearchText())
            val models = packs.flatMap { it.models }.associateBy { it.name }
            val find = models.getValue("scrfd-500m")
            val mbf = models.getValue("arcface-mbf")
            val r50 = models.getValue("arcface-r50")
            val encoder = models.getValue(SIGLIP2_IMAGE)
            val query = Query(models.getValue("siglip2-b16-text"), models.getValue("siglip2-tokenizer"))
            val first = Pass.Find(PassId.Faces, 10, Analysis.FACES_VERSION, find, mbf, Select.Every)
            val gate = Select.Gated(PassId.Faces, REFINE_GATE)

            fun refine(finder: String) =
                Pass.Find(PassId.Refine, 20, Analysis.FACES_VERSION, models.getValue(finder), mbf, gate)
            val plans =
                listOf(
                    Plan(Component.People, PeopleMode.Standard, listOf(first, refine("scrfd-2.5g")), mbf),
                    Plan(
                        Component.People,
                        PeopleMode.MostAccurate,
                        listOf(
                            first,
                            refine("scrfd-10g"),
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
            return ModelCatalog(packs, plans)
        }

        private const val RELEASE_URL = "https://github.com/deepinsight/insightface/releases/download/v0.7/"

        private val INSIGHTFACE =
            Licence(
                name = "InsightFace: non-commercial research only",
                url = "https://github.com/deepinsight/insightface#license",
                text =
                    "The training data containing the annotation (and the models trained with these " +
                        "data) are available for non-commercial research purposes only.",
                needsConsent = true,
            )

        private fun scrfd(vararg outputs: String) =
            Contract.Image("input.1", 640, 640, 127.5f, 128f, outputs.toList(), 0)

        private val BUFFALO_M =
            Download.Zip(
                RELEASE_URL + "buffalo_m.zip",
                "d98264bd8f2dc75cbc2ddce2a14e636e02bb857b3051c234b737bf3b614edca9",
                275_951_529,
                listOf("det_2.5g.onnx"),
            )

        private val BUFFALO_L =
            Download.Zip(
                RELEASE_URL + "buffalo_l.zip",
                "80ffe37d8a5940d59a7384c201a2a38d4741f2f3c51eef46ebb28218a7b0ca2f",
                288_621_354,
                listOf("det_10g.onnx", "w600k_r50.onnx"),
            )

        private fun scrfd25g(): ModelPack {
            val sha = "041f73f47371333d1d17a6fee6c8ab4e6aecabefe398ff32cca4e2d5eaee0af9"
            return ModelPack(
                id = "insightface-scrfd-2.5g",
                version = 1,
                component = Component.People,
                downloads =
                    listOf(
                        Download.ZipEntry("buffalo_m/det_2.5g.onnx", sha, 3_292_009, BUFFALO_M, compressed = 3_051_684),
                    ),
                models =
                    listOf(
                        Model(
                            Role.FaceDetector,
                            "scrfd-2.5g",
                            "det_2.5g.onnx",
                            sha,
                            3_292_009,
                            scrfd("446", "466", "486", "449", "469", "489", "452", "472", "492"),
                            sessionBytes = SCRFD_2_5G_BYTES,
                        ),
                    ),
                licence = INSIGHTFACE,
            )
        }

        private fun scrfd10g(): ModelPack {
            val sha = "5838f7fe053675b1c7a08b633df49e7af5495cee0493c7dcf6697200b85b5b91"
            return ModelPack(
                id = "insightface-scrfd-10g",
                version = 1,
                component = Component.People,
                downloads =
                    listOf(
                        Download.ZipEntry("det_10g.onnx", sha, 16_923_827, BUFFALO_L, compressed = 15_721_951),
                    ),
                models =
                    listOf(
                        Model(
                            Role.FaceDetector,
                            "scrfd-10g",
                            "det_10g.onnx",
                            sha,
                            16_923_827,
                            scrfd("448", "471", "494", "451", "474", "497", "454", "477", "500"),
                            sessionBytes = SCRFD_10G_BYTES,
                        ),
                    ),
                licence = INSIGHTFACE,
            )
        }

        private fun arcfaceR50(): ModelPack {
            val sha = "4c06341c33c2ca1f86781dab0e829f88ad5b64be9fba56e56bc9ebdefc619e43"
            return ModelPack(
                id = "insightface-arcface-r50",
                version = 1,
                component = Component.People,
                downloads =
                    listOf(
                        Download.ZipEntry("w600k_r50.onnx", sha, 174_383_860, BUFFALO_L, compressed = 160_260_914),
                    ),
                models =
                    listOf(
                        Model(
                            Role.FaceEmbedder,
                            "arcface-r50",
                            "w600k_r50.onnx",
                            sha,
                            174_383_860,
                            Contract.Image("input.1", 112, 112, 127.5f, 127.5f, listOf("683"), 512),
                            ARCFACE_R50,
                            R50_BYTES,
                            Accelerator.Xnnpack,
                        ),
                    ),
                licence = INSIGHTFACE,
            )
        }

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
                            url = RELEASE_URL + "buffalo_sc.zip",
                            sha256 = "57d31b56b6ffa911c8a73cfc1707c73cab76efe7f13b675a05223bf42de47c72",
                            bytes = 14_969_382,
                            holds = listOf("det_500m.onnx", "w600k_mbf.onnx"),
                        ),
                    ),
                models =
                    listOf(
                        Model(
                            Role.FaceDetector,
                            "scrfd-500m",
                            "det_500m.onnx",
                            "5e4447f50245bbd7966bd6c0fa52938c61474a04ec7def48753668a9d8b4ea3a",
                            2_524_817,
                            scrfd("443", "468", "493", "446", "471", "496", "449", "474", "499"),
                            sessionBytes = SCRFD_500M_BYTES,
                        ),
                        Model(
                            Role.FaceEmbedder,
                            "arcface-mbf",
                            "w600k_mbf.onnx",
                            "9cc6e4a75f0e2bf0b1aed94578f144d15175f357bdc05e815e5c4a02b319eb4f",
                            13_616_099,
                            Contract.Image("input.1", 112, 112, 127.5f, 127.5f, listOf("516"), 512),
                            MOBILEFACENET,
                            MBF_BYTES,
                        ),
                    ),
                licence = INSIGHTFACE,
            )

        /**
         * SigLIP 2 B/16-224's image tower as litert-community publishes it (fp16 weights): scored as
         * PyTorch fp32 on COCO through the app's decode path. Its output is unit length.
         */
        private fun photoSearch() =
            ModelPack(
                id = "litert-community-siglip2-b16-224",
                version = 1,
                component = Component.PhotoSearch,
                downloads =
                    listOf(
                        Download.File(
                            url =
                                "https://huggingface.co/litert-community/SigLIP2-base-patch16-224/resolve/" +
                                    "509b5cbcf1a849f37696be08f8297c6cd3050bf4/siglip2_base_224_fp16.tflite",
                            sha256 = SIGLIP2_IMAGE_SHA256,
                            bytes = SIGLIP2_IMAGE_BYTES,
                            file = "siglip2_base_224_fp16.tflite",
                        ),
                    ),
                models =
                    listOf(
                        Model(
                            Role.ImageEncoder,
                            SIGLIP2_IMAGE,
                            "siglip2_base_224_fp16.tflite",
                            SIGLIP2_IMAGE_SHA256,
                            SIGLIP2_IMAGE_BYTES,
                            Contract.Image("args_0", 224, 224, 127.5f, 127.5f, listOf("output_0"), 768),
                            sessionBytes = SIGLIP2_BYTES,
                            accelerator = Accelerator.Gpu,
                        ),
                    ),
                licence =
                    Licence(
                        name = "Apache License 2.0",
                        url = "https://www.apache.org/licenses/LICENSE-2.0",
                        text =
                            "SigLIP 2 by Google, converted to LiteRT by litert-community. Licensed under the " +
                                "Apache License, Version 2.0.",
                        needsConsent = false,
                    ),
            )

        private const val SIGLIP2_IMAGE = "siglip2-b16-image"
        private const val SIGLIP2_IMAGE_SHA256 = "a30ebb7b3ee15eaa68a18f9ab6a2ed740c15c343d25d898dc482317473320854"
        private const val SIGLIP2_IMAGE_BYTES = 185_437_744L

        /**
         * SigLIP 2 B/16-224's text tower as onnx-community publishes it (4-bit weights, fp16 activations),
         * with Gemma's tokenizer from Google's own release. On COCO, with lowercased captions against the
         * LiteRT image tower above, it ranks the right photo first 51.7% of the time, against 51.9% at fp32.
         */
        private fun photoSearchText() =
            ModelPack(
                id = "onnx-community-siglip2-b16-224-text",
                version = 1,
                component = Component.PhotoSearch,
                downloads =
                    listOf(
                        Download.File(
                            url =
                                "https://huggingface.co/onnx-community/siglip2-base-patch16-224-ONNX/resolve/" +
                                    "ba1f3b0843f24bc5417d38e19c37b287d719b2f4/onnx/text_model_q4f16.onnx",
                            sha256 = SIGLIP2_TEXT_SHA256,
                            bytes = SIGLIP2_TEXT_FILE_BYTES,
                            file = "text_model_q4f16.onnx",
                        ),
                        Download.File(
                            url =
                                "https://huggingface.co/google/siglip2-base-patch16-224/resolve/" +
                                    "75de2d55ec2d0b4efc50b3e9ad70dba96a7b2fa2/tokenizer.model",
                            sha256 = TOKENIZER_SHA256,
                            bytes = TOKENIZER_FILE_BYTES,
                            file = "tokenizer.model",
                        ),
                    ),
                models =
                    listOf(
                        Model(
                            Role.TextEncoder,
                            "siglip2-b16-text",
                            "text_model_q4f16.onnx",
                            SIGLIP2_TEXT_SHA256,
                            SIGLIP2_TEXT_FILE_BYTES,
                            Contract.Text("input_ids", 64, "pooler_output", 768),
                            sessionBytes = SIGLIP2_TEXT_BYTES,
                        ),
                        Model(
                            Role.Tokenizer,
                            "siglip2-tokenizer",
                            "tokenizer.model",
                            TOKENIZER_SHA256,
                            TOKENIZER_FILE_BYTES,
                            Contract.Vocabulary,
                            sessionBytes = TOKENIZER_BYTES,
                        ),
                    ),
                licence =
                    Licence(
                        name = "Apache License 2.0",
                        url = "https://www.apache.org/licenses/LICENSE-2.0",
                        text =
                            "SigLIP 2 and its tokenizer by Google, the text tower converted to ONNX by " +
                                "onnx-community. Licensed under the Apache License, Version 2.0.",
                        needsConsent = false,
                    ),
            )

        private const val SIGLIP2_TEXT_SHA256 = "596e67924c3d4b15d30f7532d892da13cfe26fbc229b4442a911bfce16498154"
        private const val SIGLIP2_TEXT_FILE_BYTES = 442_779_433L
        private const val TOKENIZER_SHA256 = "61a7b147390c64585d6c3543dd6fc636906c9af3865a5548f27f31aee1d4c8e2"
        private const val TOKENIZER_FILE_BYTES = 4_241_003L

        /** Last, as it reads the values above. */
        val RELEASE = release()
    }
}

/** Which models to offer and where they may be downloaded from: [hosts] and [schemes] bound every fetch. */
class ModelSource(val catalog: ModelCatalog, val hosts: Set<String>, val schemes: Set<String>) {
    companion object {
        val RELEASE = ModelSource(ModelCatalog.RELEASE, ModelCatalog.HOSTS, setOf("https"))
    }
}
