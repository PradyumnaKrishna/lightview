// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.pipeline

/**
 * The settings screen's mobile-data switches, each allowing what it names on a metered network.
 *
 * @property key as kept in settings and in a one-off yes, from before the switches had these names.
 */
enum class MobileData(val key: String) {
    /** Originals the user opens to view or play. */
    Originals("Opened"),

    /** Listing Drive folders and reading or fetching details. */
    Indexing("Check"),

    Previews("Previews"),

    Backups("Backup"),
    ;

    companion object {
        val ON_BY_DEFAULT: Set<MobileData> = setOf(Originals, Indexing)

        fun stored(key: String): MobileData? = entries.firstOrNull { it.key == key }
    }
}
