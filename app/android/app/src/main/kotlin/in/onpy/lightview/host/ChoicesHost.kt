// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.host

import `in`.onpy.lightview.engine.android.AlbumChange
import `in`.onpy.lightview.engine.android.AlbumItemsChange
import `in`.onpy.lightview.engine.android.CreateAlbumResult
import `in`.onpy.lightview.engine.android.LightViewEngine
import `in`.onpy.lightview.engine.user.Mark
import `in`.onpy.lightview.host.choices.AlbumOutcome
import `in`.onpy.lightview.host.choices.ChoicesApi
import `in`.onpy.lightview.host.choices.CreatedAlbumMessage
import `in`.onpy.lightview.host.choices.ItemsChangeMessage
import `in`.onpy.lightview.host.choices.MarkMessage

/** The user's choices over contract v2: marks and albums, by item ID. [Choices] runs on IO itself. */
internal class ChoicesHost(private val engine: () -> LightViewEngine) : ChoicesApi {
    /** The choices, reached off the main thread: the first engine call opens the databases. */
    private suspend fun choices() = io { engine().choices }

    override suspend fun setMark(itemIds: List<String>, mark: MarkMessage, on: Boolean): ItemsChangeMessage {
        val engineMark =
            when (mark) {
                MarkMessage.FAVORITE -> Mark.Favorite
                MarkMessage.ARCHIVED -> Mark.Archived
                MarkMessage.HIDDEN -> Mark.Hidden
            }
        val change = choices().setMark(itemIds, engineMark, on)
        return ItemsChangeMessage(AlbumOutcome.DONE, change.changed, change.notReady)
    }

    override suspend fun createAlbum(name: String): CreatedAlbumMessage =
        when (val created = choices().createAlbum(name)) {
            is CreateAlbumResult.Created -> CreatedAlbumMessage(AlbumOutcome.DONE, created.albumId)
            CreateAlbumResult.InvalidName -> CreatedAlbumMessage(AlbumOutcome.INVALID_NAME)
        }

    override suspend fun renameAlbum(albumId: String, name: String): AlbumOutcome =
        choices().renameAlbum(albumId, name).toMessage()

    override suspend fun deleteAlbum(albumId: String): AlbumOutcome = choices().deleteAlbum(albumId).toMessage()

    override suspend fun addToAlbum(albumId: String, itemIds: List<String>): ItemsChangeMessage =
        choices().addToAlbum(albumId, itemIds).toMessage()

    override suspend fun removeFromAlbum(albumId: String, itemIds: List<String>): ItemsChangeMessage =
        choices().removeFromAlbum(albumId, itemIds).toMessage()

    override suspend fun setAlbumCover(albumId: String, itemId: String?): AlbumOutcome =
        choices().setAlbumCover(albumId, itemId).toMessage()

    private fun AlbumChange.toMessage() =
        when (this) {
            AlbumChange.Done -> AlbumOutcome.DONE
            AlbumChange.NotFound -> AlbumOutcome.NOT_FOUND
            AlbumChange.InvalidName -> AlbumOutcome.INVALID_NAME
            AlbumChange.NotReady -> AlbumOutcome.NOT_READY
        }

    private fun AlbumItemsChange.toMessage() = ItemsChangeMessage(result.toMessage(), emptyList(), notReady)
}
