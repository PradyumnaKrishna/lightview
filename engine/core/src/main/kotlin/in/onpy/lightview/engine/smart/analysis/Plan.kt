// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.analysis

import `in`.onpy.lightview.engine.models.AnalysisKind
import `in`.onpy.lightview.engine.models.Component
import `in`.onpy.lightview.engine.models.Model
import `in`.onpy.lightview.engine.models.ModelKey
import `in`.onpy.lightview.engine.models.Role

/**
 * [comparer] is the model People must end up grouping with; [query] is what Photo search's words go through.
 */
data class Plan(val component: Component, val passes: List<Pass>, val comparer: Model?, val query: Query? = null) {
    init {
        require(query == null || passes.any { it is Pass.Encode }) { "$component's words have no image encoder" }
    }

    val models: List<Model> get() = passes.flatMap { it.models } + query?.models.orEmpty()
}

/** Words are tokenized with [tokenizer] and encoded with [encoder]. */
data class Query(val encoder: Model, val tokenizer: Model) {
    init {
        require(
            encoder.role == Role.TextEncoder && tokenizer.role == Role.Tokenizer,
        ) { "Not a text encoder and tokenizer" }
    }

    val models: List<Model> get() = listOf(encoder, tokenizer)
}

/** Values are kept in the database. */
enum class PassId(val value: String, val kind: AnalysisKind) {
    Faces("faces", AnalysisKind.Faces),
    Image("image", AnalysisKind.Image),
}

/** Ranks order every pass of every plan. */
sealed interface Pass {
    val id: PassId
    val rank: Int

    val version: Long
    val models: List<Model>

    /** A pass opens all its models at once. */
    val sessionBytes: Long get() = models.sumOf { it.sessionBytes }

    val kind: AnalysisKind get() = id.kind

    /** No pack id or pack version: only model files and [version]. */
    val derivation: String get() = "${id.value}/${models.joinToString("+") { it.key.value }}/$version"

    /** Replaces the photo's face set. */
    data class Find(
        override val id: PassId,
        override val rank: Int,
        override val version: Long,
        val finder: Model,
        val comparer: Model,
    ) : Pass {
        override val models get() = listOf(finder, comparer)
    }

    data class Encode(
        override val id: PassId,
        override val rank: Int,
        override val version: Long,
        val encoder: Model,
    ) : Pass {
        override val models get() = listOf(encoder)

        val set: ImageSet get() = ImageSet(encoder.key, version)
    }
}

/** The vectors one encoder file makes under one pre-processing version: only one set is ever compared. */
data class ImageSet(val encoder: ModelKey, val version: Long)
