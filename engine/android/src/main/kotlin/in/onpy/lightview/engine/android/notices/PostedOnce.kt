// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.notices

import android.app.Notification
import android.app.NotificationManager
import android.content.Context

/** Remembered only once shown: while notifications are off, a later check tries again. */
internal class PostedOnce(private val context: Context, prefs: String, private val id: Int) {
    // Opened lazily: both posters are built with the engine.
    private val store by lazy { context.getSharedPreferences(prefs, Context.MODE_PRIVATE) }

    /** Takes it off the screen, still remembered as shown. */
    fun hide() = context.getSystemService(NotificationManager::class.java).cancel(id)

    fun clear() {
        hide()
        store.edit().remove(POSTED).apply()
    }

    /**
     * Posts [notification] unless [key] is the one last shown. A last shown equal to [shownAs], what an
     * older build stored for the same notice, is the same notice: it becomes [key], and nothing posts.
     */
    fun post(key: String, shownAs: String? = null, notification: () -> Notification) {
        val last = store.getString(POSTED, null)
        if (last == key) return
        if (shownAs != null && last == shownAs) return store.edit().putString(POSTED, key).apply()
        if (Notifications.post(context, id, notification())) store.edit().putString(POSTED, key).apply()
    }

    private companion object {
        const val POSTED = "posted"
    }
}
