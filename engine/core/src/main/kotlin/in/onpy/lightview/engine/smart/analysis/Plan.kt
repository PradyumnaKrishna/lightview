// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.analysis

import `in`.onpy.lightview.engine.models.AnalysisKind
import `in`.onpy.lightview.engine.models.Component
import `in`.onpy.lightview.engine.models.Model
import `in`.onpy.lightview.engine.models.ModelKey
import `in`.onpy.lightview.engine.models.Role

enum class PeopleMode { Standard, MostAccurate }

/**
 * [mode] null: the same under every mode. [comparer] is the model People must end up grouping with;
 * [query] is what Photo search's words go through.
 */
data class Plan(
    val component: Component,
    val mode: PeopleMode?,
    val passes: List<Pass>,
    val comparer: Model?,
    val query: Query? = null,
) {
    init {
        require(query == null || passes.any { it is Pass.Encode }) { "$component's words have no image encoder" }
    }

    val comparers: Set<ModelKey>
        get() = passes.flatMap { it.models }.filter { it.role == Role.FaceEmbedder }.mapTo(HashSet()) { it.key }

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
    Refine("faces.refine", AnalysisKind.Faces),
    Compare("faces.compare", AnalysisKind.Faces),
    Image("image", AnalysisKind.Image),
}

sealed interface Select {
    data object Every : Select

    /** Photos [after] left with a face, or with its best raw score at [gate] or more. */
    data class Gated(val after: PassId, val gate: Float) : Select

    /** Photos whose deepest current pass of the kind found faces: it works on those faces. */
    data object WithFaces : Select
}

/** Ranks order every pass of every plan. */
sealed interface Pass {
    val id: PassId
    val rank: Int

    val version: Long
    val models: List<Model>
    val select: Select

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
        override val select: Select,
    ) : Pass {
        override val models get() = listOf(finder, comparer)
    }

    data class Compare(
        override val id: PassId,
        override val rank: Int,
        override val version: Long,
        val comparer: Model,
        override val select: Select = Select.WithFaces,
    ) : Pass {
        override val models get() = listOf(comparer)
    }

    data class Encode(
        override val id: PassId,
        override val rank: Int,
        override val version: Long,
        val encoder: Model,
        override val select: Select = Select.Every,
    ) : Pass {
        override val models get() = listOf(encoder)

        val set: ImageSet get() = ImageSet(encoder.key, version)
    }
}

/** The vectors one encoder file makes under one pre-processing version: only one set is ever compared. */
data class ImageSet(val encoder: ModelKey, val version: Long)
