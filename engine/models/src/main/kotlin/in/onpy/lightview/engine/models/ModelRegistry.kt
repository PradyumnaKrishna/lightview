// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.models

import `in`.onpy.lightview.engine.common.parsedOrNull
import `in`.onpy.lightview.engine.common.strings
import org.json.JSONObject

/**
 * Single source of truth for the five model slots, each keyed by SHA-256 so the top entry is the
 * active release file and older entries remain searchable by hash for fallback mirrors.
 *
 * Bundled at [RESOURCE]; the remote copy at [ModelCatalog.REGISTRY_URL] is searched by SHA-256 for
 * fallback mirror URLs only and is never trusted for hashes or sizes.
 */
internal object ModelRegistry {
    private const val RESOURCE = "/models-registry.json"
    private const val SHA256_LENGTH = 64

    private val ROLES =
        linkedMapOf(
            "face_detector" to Role.FaceDetector,
            "face_recognizer" to Role.FaceEmbedder,
            "image_encoder" to Role.ImageEncoder,
            "text_encoder" to Role.TextEncoder,
            "tokenizer" to Role.Tokenizer,
        )

    private val NAMES: Map<Role, String> = ROLES.entries.associate { (key, role) -> role to key }

    data class Entry(
        val component: Component,
        val file: String,
        val sha256: String,
        val bytes: Long,
        val urls: List<String>,
        val licence: ModelPack.Licence,
        val preprocessor: JSONObject? = null,
        val sessionBytes: Long = 0,
        val accelerator: Accelerator? = null,
    ) {
        fun toDownload() = ModelPack.Download(urls, sha256, bytes, file)
    }

    /** Every required slot, keyed by role, from the bundled registry. */
    val bundled: Map<Role, Entry> by lazy {
        val text =
            requireNotNull(ModelRegistry::class.java.getResourceAsStream(RESOURCE)) {
                "Missing $RESOURCE"
            }.bufferedReader().use { it.readText() }
        requireNotNull(parse(text)) { "Malformed $RESOURCE" }
    }

    fun nameOf(role: Role): String = NAMES.getValue(role)

    fun parse(json: String): Map<Role, Entry>? = parsedOrNull { parseRegistry(json, JSONObject(json)) }

    /**
     * Fallback mirror URLs for [sha256], looked up directly under `models.<role>.<sha256>.urls`.
     * Remote hashes and sizes are never returned.
     */
    fun mirrors(json: String, sha256: String): List<String>? =
        parsedOrNull {
            val models = JSONObject(json).optJSONObject("models") ?: return@parsedOrNull null
            val urls = LinkedHashSet<String>()
            for (slot in models.keys()) {
                val entry = models.optJSONObject(slot)?.optJSONObject(sha256) ?: continue
                entry.optJSONArray("urls")?.strings()?.filterTo(urls) { it.isNotBlank() }
            }
            urls.toList().ifEmpty { null }
        }

    private fun parseRegistry(raw: String, document: JSONObject): Map<Role, Entry> {
        require(document.optInt("version", 0) == 1) { "Unsupported registry version" }
        val models = document.getJSONObject("models")
        require(models.keys().asSequence().toSet() == ROLES.keys) {
            "Registry must name exactly the required model slots"
        }
        return buildMap {
            for ((slot, role) in ROLES) {
                val byHash = models.getJSONObject(slot)
                val sha256 = topHash(raw, slot, byHash)
                put(role, parseEntry(slot, sha256, byHash.getJSONObject(sha256)))
            }
        }
    }

    // org.json on the JVM uses HashMap, so locate the top key in the raw JSON after the slot key.
    private fun topHash(raw: String, slot: String, byHash: JSONObject): String {
        val hashes = byHash.keys().asSequence().toList()
        require(hashes.isNotEmpty()) { "$slot has no model entry" }
        if (hashes.size == 1) return hashes.single()
        val after = raw.indexOf("\"$slot\"").coerceAtLeast(0)
        return hashes.minBy { hash ->
            val at = raw.indexOf("\"$hash\"", after)
            if (at >= 0) at else Int.MAX_VALUE
        }
    }

    private fun parseEntry(slot: String, sha256: String, obj: JSONObject): Entry {
        val componentName = obj.getString("component")
        val component =
            Component.entries.firstOrNull { it.id == componentName }
                ?: error("Unknown component $componentName for $slot")
        val file = obj.getString("file")
        val bytes = obj.getLong("bytes")
        val urls = obj.getJSONArray("urls").strings().filter { it.isNotBlank() }
        require(file.isNotBlank()) { "$slot has no file" }
        require(sha256.length == SHA256_LENGTH) { "$slot has an invalid SHA-256" }
        require(bytes > 0) { "$slot has an invalid byte size" }
        require(urls.isNotEmpty()) { "$slot has no URLs" }
        val sessionBytes = obj.optLong("session_bytes", 0L)
        require(sessionBytes >= 0) { "Invalid session_bytes for $slot" }
        val accelerator =
            obj.optString("accelerator", "").takeIf { it.isNotBlank() }?.let { name ->
                when (name.lowercase()) {
                    "gpu" -> Accelerator.Gpu
                    else -> error("Unknown accelerator $name for $slot")
                }
            }
        val licence = obj.getJSONObject("licence")
        return Entry(
            component = component,
            file = file,
            sha256 = sha256,
            bytes = bytes,
            urls = urls,
            licence =
                ModelPack.Licence(
                    name = licence.getString("name"),
                    url = licence.getString("url"),
                    text = licence.getString("text"),
                ),
            preprocessor = obj.optJSONObject("preprocessor"),
            sessionBytes = sessionBytes,
            accelerator = accelerator,
        )
    }
}
