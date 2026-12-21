// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine

import com.lemonappdev.konsist.api.Konsist
import com.lemonappdev.konsist.api.provider.KoNameProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The core's groups depend downward only: a package imports from its own group or a lower one. The
 * root package, which builds the engine, sits above them all.
 */
class LayerArchitectureTest {
    private val core = Konsist.scopeFromProduction("engine/core")
    private val source = Konsist.scopeFromProduction("engine/source")

    // Each constructor parameter, function parameter and property, as (package, owner.name, type).
    private val typed by lazy {
        core.classes(includeNested = true).flatMap { cls ->
            cls.primaryConstructor?.parameters.orEmpty().map {
                Triple(cls.packagee?.name, "${cls.name}.${it.name}", it.type.text)
            }
        } +
            core.functions(includeNested = true, includeLocal = true).flatMap { fn ->
                fn.parameters.map { Triple(fn.packagee?.name, "${fn.name}.${it.name}", it.type.text) }
            } +
            core.properties(includeNested = true).map {
                Triple(
                    it.packagee?.name,
                    "${(it.containingDeclaration as? KoNameProvider)?.name}.${it.name}",
                    it.type?.text,
                )
            }
    }

    @Test
    fun `groups import only from their own or a lower group`() {
        val files = core.files.filter { inEngine(it.packagee!!.name) }
        val up =
            files
                .flatMap { file ->
                    val from = group(file.packagee!!.name)
                    file.imports
                        .map { it.name }
                        .filter(::inEngine)
                        .map { from to group(packageOf(it)) }
                }.filter { (from, to) -> rank(to) > rank(from) }
                .map { (from, to) -> "$from -> ${to.ifEmpty { "(root)" }}" }
                .toSortedSet()

        assertTrue(files.size >= 150, "scanned only ${files.size} files")
        assertEquals(sortedSetOf(), up)
    }

    @Test
    fun `inside browse, the ports, search and timeline import nothing above them`() {
        val files = core.files.filter { browsePart(it.packagee!!.name) in BROWSE }
        val up =
            files
                .flatMap { file ->
                    val from = browsePart(file.packagee!!.name)
                    file.imports
                        .map { browsePart(packageOf(it.name)) }
                        .filter { it in BROWSE && BROWSE.indexOf(it) > BROWSE.indexOf(from) }
                        .map { "$from -> $it" }
                }.toSortedSet()

        assertEquals(BROWSE.toSet(), files.mapTo(HashSet()) { browsePart(it.packagee!!.name) })
        assertEquals(sortedSetOf(), up)
    }

    @Test
    fun `inside source, the contract imports neither crypt nor Drive, and they don't import each other`() {
        val files = source.files.toList()
        val crossing =
            files
                .flatMap { file ->
                    val from = group(file.packagee!!.name)
                    file.imports
                        .map { group(packageOf(it.name)) }
                        .filter { it in SOURCE_PROVIDERS && it != from }
                        .map { "$from -> $it" }
                }.toSortedSet()

        assertTrue(files.size >= 15, "scanned only ${files.size} files")
        assertEquals(setOf("source") + SOURCE_PROVIDERS, files.mapTo(HashSet()) { group(it.packagee!!.name) })
        assertEquals(sortedSetOf(), crossing)
    }

    @Test
    fun `only the platform's ports take the whole scheduler`() {
        assertEquals(setOf("WorkPorts.scheduler"), takers(Regex("""\bScheduler\b""")))
    }

    // Components ask for work through WorkRequests; the lanes and the scheduler's roles stay with work.
    @Test
    fun `only work and the root take the lanes' machinery or the scheduler's roles, and the settings what they set`() {
        val machinery =
            Regex("""\b(LaneAsks|LaneState|Lanes|WorkLoop|NowActions|LaneRuns|ScheduleFollowing|Pipeline(?!\.))\b""")
        val allowed = mapOf("$ROOT.system.settings" to setOf("LaneAsks", "ScheduleFollowing"))

        assertEquals(
            emptySet(),
            takers(machinery) { pkg, name -> pkg == ROOT || pkg == "$ROOT.work" || name in allowed[pkg].orEmpty() },
        )
    }

    private fun takers(type: Regex, allowed: (pkg: String, name: String) -> Boolean = { _, _ -> false }) =
        typed
            .filter { (pkg, _, text) ->
                type.findAll(text.orEmpty()).any { !allowed(pkg.orEmpty().unquoted(), it.value) }
            }.map { it.second }
            .toSet()

    // A part of browse and the packages under it count as one.
    private fun browsePart(pkg: String) = group(pkg).split('.').take(2).joinToString(".")

    private fun inEngine(name: String) = name.unquoted().let { it == ROOT || it.startsWith("$ROOT.") }

    // The group is empty for the root package.
    private fun group(pkg: String) = pkg.unquoted().removePrefix(ROOT).removePrefix(".")

    // An import names a class, something inside one, or a top-level function or property.
    private fun packageOf(import: String): String {
        val parts = import.split('.')
        val type = parts.indexOfFirst { it.first().isUpperCase() }
        return parts.take(if (type < 0) parts.size - 1 else type).joinToString(".")
    }

    private fun String.unquoted() = replace("`", "")

    private fun rank(pkg: String): Int {
        if (pkg.isEmpty()) return ORDER.size
        val group = pkg.substringBefore('.')
        return ORDER.indexOf(GENERATED[group] ?: group).also { check(it >= 0) { "no layer for $pkg" } }
    }

    private companion object {
        const val ROOT = "in.onpy.lightview.engine"

        val ORDER =
            listOf(
                "common",
                "source",
                "media",
                "models",
                "data",
                "work",
                "library",
                "smart",
                "browse",
                "backup",
                "system",
            )

        val SOURCE_PROVIDERS = setOf("source.crypt", "source.drive")

        // The ports' package first, then each part above the ones before it.
        val BROWSE = listOf("browse", "browse.search", "browse.timeline", "browse.viewer")

        // SQLDelight's generated database packages.
        val GENERATED = mapOf("catalog" to "data", "kept" to "data", "user" to "data", "derived" to "data")
    }
}
