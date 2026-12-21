// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.notices

import android.app.Notification
import android.content.Context
import `in`.onpy.lightview.engine.android.R
import `in`.onpy.lightview.engine.source.SourceError

/** Posted once while the phone's photos are in the library and the app can't see them; cleared once it can. */
internal class PhoneAccessNotice(private val context: Context) {
    private val posted = PostedOnce(context, "phone_access", Notifications.PHONE_ACCESS)

    /** [failed] is what the phone's last update returned: only its own condition posts or clears. */
    fun show(failed: SourceError?) {
        when (failed) {
            SourceError.PermissionRevoked -> posted.post(KEY, ::notification)
            null -> posted.clear()
            else -> Unit
        }
    }

    // The app's banner asks Android for access, so the tap and Allow both open it.
    private fun notification(): Notification {
        val open = Notifications.open(context, null)
        return Notification
            .Builder(context, Notifications.PROBLEMS_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Light View can't see this phone's photos")
            .setContentText("Allow access to show them and add new ones.")
            .setContentIntent(open)
            .setAutoCancel(true)
            .apply { if (open != null) addAction(Notification.Action.Builder(null, "Allow", open).build()) }
            .build()
    }

    private companion object {
        const val KEY = "phone-access-lost"
    }
}
