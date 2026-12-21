// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.notices

import android.app.Notification
import android.app.NotificationManager
import android.content.Context

/** Remembered only once shown: while notifications are off, a later check tries again. */
internal class PostedOnce(private val context: Context, prefs: String, private val id: Int) {
    // Opened lazily: both posters are built with the engine.
    private val store by lazy { context.getSharedPreferences(prefs, Context.MODE_PRIVATE) }

    fun clear() {
        context.getSystemService(NotificationManager::class.java).cancel(id)
        store.edit().remove(POSTED).apply()
    }

    /** Posts [notification] unless [key] is the one last shown. */
    fun post(key: String, notification: () -> Notification) {
        if (store.getString(POSTED, null) == key) return
        if (Notifications.post(context, id, notification())) store.edit().putString(POSTED, key).apply()
    }

    private companion object {
        const val POSTED = "posted"
    }
}
