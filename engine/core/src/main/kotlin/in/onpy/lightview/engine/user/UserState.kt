// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.user

/** Everything the user chose, folded: the current marks and albums. */
data class UserState(val marks: List<MarkEntry>, val albums: List<AlbumEntry>) {
    /** Every fingerprint the state names. */
    val fingerprints: Set<Fingerprint>
        get() =
            (
                marks.map { it.fingerprint } +
                    albums.flatMap { a -> a.items.map { it.fingerprint } + listOfNotNull(a.cover) }
            ).toSet()
}

data class MarkEntry(val fingerprint: Fingerprint, val mark: Mark, val markedAt: Long)

data class AlbumEntry(
    val id: String,
    val name: AlbumName,
    val cover: Fingerprint?,
    val createdAt: Long,
    val updatedAt: Long,
    val items: List<AlbumItemEntry>,
)

data class AlbumItemEntry(val fingerprint: Fingerprint, val addedAt: Long)
