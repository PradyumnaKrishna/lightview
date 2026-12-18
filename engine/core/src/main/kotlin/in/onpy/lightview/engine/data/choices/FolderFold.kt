// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.data.choices

/**
 * A pure function of the log's winners and this device's choices, so folding again, in any order,
 * gives the same answer. A folder with no choice of its own is shown when a folder shown here moved
 * to it (through every later move), and hides what the old place hid.
 */
class FolderFold(
    val library: Map<String, LibraryFolder>,
    val excluded: Map<String, Set<String>>,
    val removed: Set<String>,
    val movedTo: Map<String, String>,
    val choices: Map<String, Boolean>,
    private val skipped: Map<String, Set<String>>,
) {
    /** Null when [key] didn't move, or its moves end out of the library. */
    fun placeOf(key: String): String? {
        val seen = mutableSetOf(key)
        var at = key
        while (at in removed) {
            at = movedTo[at]?.takeIf { seen.add(it) } ?: return null
        }
        return at.takeIf { it in library }
    }

    private val inherited: Map<String, List<String>> =
        choices
            .filter { (key, on) -> on && key in removed }
            .keys
            .mapNotNull { from -> placeOf(from)?.let { it to from } }
            .groupBy({ it.first }, { it.second })

    val shown: Set<String> =
        library.keys.filterTo(mutableSetOf()) { key -> choices[key] ?: (key in inherited) }

    fun skippedIn(key: String): Set<String> =
        skipped[key].orEmpty() + inherited[key].orEmpty().flatMap { skipped[it].orEmpty() }

    /** Unhiding a folder in [key] clears it in these too. */
    fun earlierPlacesOf(key: String): List<String> = inherited[key].orEmpty()

    val folders: List<LibraryFolder> get() = library.values.map { it.copy(shown = it.key in shown) }
}
