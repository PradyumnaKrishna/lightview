// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.data.identity

/**
 * `locator|size|modified_at`, the rule of the `asset_content` view's fallback. Kept data may live under another key:
 * a moved file keeps its old one, and `KeptStore.putRead` reuses a fingerprint's.
 */
object ContentKey {
    fun of(locator: String, size: Long, modifiedAt: Long): String = "$locator|$size|$modifiedAt"

    /** For restored content no listed file names yet. */
    fun restored(size: Long, fingerprint: Fingerprint): String = "restored|$size|${fingerprint.hex}"

    /** The locator may contain `|`. */
    fun sizeOf(key: String): Long =
        if (key.startsWith("restored|")) {
            key.split('|')[1].toLong()
        } else {
            key.substringBeforeLast('|').substringAfterLast('|').toLong()
        }
}
