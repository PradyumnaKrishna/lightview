// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.user

data class UserState(val marks: List<MarkEntry>, val albums: List<AlbumEntry>)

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
