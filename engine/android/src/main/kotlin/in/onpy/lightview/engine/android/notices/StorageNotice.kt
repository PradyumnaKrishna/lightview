// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.notices

import android.app.Notification
import android.content.Context
import android.text.format.Formatter
import `in`.onpy.lightview.engine.android.R
import `in`.onpy.lightview.engine.android.work.NotificationTap
import `in`.onpy.lightview.engine.data.db.LocalStorage
import `in`.onpy.lightview.engine.work.StorageNotices
import java.time.Clock
import java.time.Duration

/** Posted once when the phone runs low on space, and again only after there was room for [AGAIN_AFTER]. */
internal class StorageNotice(private val context: Context, private val clock: Clock) : StorageNotices {
    private val posted = PostedOnce(context, PREFS, Notifications.STORAGE)
    private val store by lazy { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

    override fun show(low: Boolean) {
        val room = store.getLong(ROOM_SINCE, 0)
        val now = clock.millis()
        if (!low) {
            posted.hide()
            if (room == 0L) store.edit().putLong(ROOM_SINCE, now).apply()
            return
        }
        if (room != 0L && now - room >= AGAIN_AFTER.toMillis()) posted.clear()
        store.edit().remove(ROOM_SINCE).apply()
        posted.post(KEY) { notification() }
    }

    private fun notification(): Notification {
        val floor = Formatter.formatShortFileSize(context, LocalStorage.FLOOR_BYTES)
        return Notification
            .Builder(context, Notifications.PROBLEMS_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.lv_storage_low_title))
            .setContentText(context.getString(R.string.lv_storage_low_text, floor))
            .setContentIntent(Notifications.open(context, NotificationTap.HEALTH))
            .setAutoCancel(true)
            .build()
    }

    companion object {
        const val PREFS = "storage_notice"
        private const val KEY = "storage-low"
        private const val ROOM_SINCE = "room_since"
        val AGAIN_AFTER: Duration = Duration.ofDays(1)
    }
}
