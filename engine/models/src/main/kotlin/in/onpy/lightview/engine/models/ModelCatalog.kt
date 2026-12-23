// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.models

import `in`.onpy.lightview.engine.models.ModelPack.Contract
import org.json.JSONObject

/**
 * The model packs Light View downloads, loaded from the bundled `models-registry.json` (with
 * [REGISTRY_URL] as a mirrors-only fallback on download failure), always over pinned hosts.
 */
class ModelCatalog(val packs: List<ModelPack>) {
    init {
        require(packs.map { it.id }.toSet().size == packs.size) { "A pack id is used once" }
        val roles = packs.flatMap { it.models }.map { it.role }.toSet()
        require(roles == Role.entries.toSet()) { "Catalog must provide every model role" }
    }

    fun packOf(model: Model): ModelPack =
        packs.firstOrNull { model in it.models } ?: packs.first { pack -> pack.models.any { it.name == model.name } }

    /** The model filling [role], which every release catalog provides. */
    fun model(role: Role): Model =
        packs.firstNotNullOfOrNull { pack -> pack.models.firstOrNull { it.role == role } }
            ?: error("No model for role $role")

    private data class PackDefinition(val id: String, val component: Component, val roles: List<Role>)

    companion object {
        /** Redirects included. */
        val HOSTS: Set<String> = setOf("github.com", "githubusercontent.com", "huggingface.co", "hf.co")

        /** Fallback registry fetched only when every bundled URL for a file fails. Only its URLs are used. */
        const val REGISTRY_URL =
            "https://raw.githubusercontent.com/PradyumnaKrishna/lightview/main/" +
                "engine/models/src/main/resources/models-registry.json"

        private const val PACK_VERSION = 1

        private val PACKS =
            listOf(
                PackDefinition("lightview-people", Component.People, listOf(Role.FaceDetector, Role.FaceEmbedder)),
                PackDefinition("lightview-photo-search-image", Component.PhotoSearch, listOf(Role.ImageEncoder)),
                PackDefinition(
                    "lightview-photo-search-text",
                    Component.PhotoSearch,
                    listOf(Role.TextEncoder, Role.Tokenizer),
                ),
            )

        private fun contract(role: Role, entry: ModelRegistry.Entry): Contract =
            when (role) {
                Role.FaceDetector, Role.FaceEmbedder, Role.ImageEncoder -> {
                    val config = requireNotNull(entry.preprocessor) { "${entry.file} has no preprocessor config" }
                    requireNotNull(
                        PreprocessorConfig.parse(config),
                    ) { "${entry.file}'s preprocessor config is malformed" }
                }

                Role.TextEncoder -> {
                    val config = requireNotNull(entry.preprocessor) { "${entry.file} has no text contract" }
                    Contract.Text(
                        input = config.requiredText("input"),
                        length = config.getInt("length"),
                        output = config.getJSONArray("outputs").getString(0),
                        dimension = config.getInt("dimension"),
                    )
                }

                Role.Tokenizer -> {
                    Contract.Vocabulary
                }
            }

        private fun JSONObject.requiredText(name: String): String =
            optString(name, "").also { require(it.isNotBlank()) { "Missing $name" } }

        private fun licence(licences: List<ModelPack.Licence>): ModelPack.Licence {
            val distinct = licences.distinct()
            if (distinct.size == 1) return distinct.single()
            return ModelPack.Licence(
                name = distinct.map { it.name }.distinct().joinToString(" and "),
                url = distinct.first().url,
                text = distinct.map { it.text }.distinct().joinToString(" "),
            )
        }

        private fun pack(definition: PackDefinition, registry: Map<Role, ModelRegistry.Entry>): ModelPack {
            val entries =
                definition.roles.map { role ->
                    val entry = registry.getValue(role)
                    require(entry.component == definition.component) {
                        "${entry.file} belongs to ${entry.component}, not ${definition.component}"
                    }
                    Model(
                        role = role,
                        name = ModelRegistry.nameOf(role),
                        file = entry.file,
                        sha256 = entry.sha256,
                        bytes = entry.bytes,
                        contract = contract(role, entry),
                        sessionBytes = entry.sessionBytes,
                        accelerator = entry.accelerator,
                    )
                }
            return ModelPack(
                id = definition.id,
                version = PACK_VERSION,
                component = definition.component,
                downloads = definition.roles.map { registry.getValue(it).toDownload() },
                models = entries,
                licence = licence(definition.roles.map { registry.getValue(it).licence }),
            )
        }

        /** Last, as it reads the bundled registry. */
        val RELEASE: ModelCatalog =
            ModelRegistry.bundled.let { registry ->
                ModelCatalog(PACKS.map { pack(it, registry) })
            }
    }
}
