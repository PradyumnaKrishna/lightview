// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.host

import `in`.onpy.lightview.engine.data.choices.Mark
import `in`.onpy.lightview.host.choices.ChoicesApi
import `in`.onpy.lightview.host.choices.ItemsChangeMessage
import `in`.onpy.lightview.host.choices.MarkMessage

internal class ChoicesHost(private val engine: EngineCalls) : ChoicesApi {
    override suspend fun setMark(itemIds: List<String>, mark: MarkMessage, on: Boolean): ItemsChangeMessage {
        val engineMark =
            when (mark) {
                MarkMessage.FAVORITE -> Mark.Favorite
                MarkMessage.ARCHIVED -> Mark.Archived
                MarkMessage.HIDDEN -> Mark.Hidden
            }
        val change = engine { setMark(itemIds, engineMark, on) }
        return ItemsChangeMessage(change.changed, change.notReady)
    }
}
