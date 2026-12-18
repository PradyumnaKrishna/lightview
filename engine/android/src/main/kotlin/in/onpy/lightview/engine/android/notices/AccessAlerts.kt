// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.notices

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import `in`.onpy.lightview.engine.android.R
import `in`.onpy.lightview.engine.android.work.NotificationTap
import `in`.onpy.lightview.engine.library.connections.AccessAlert
import `in`.onpy.lightview.engine.library.connections.AccessNotices
import java.time.Clock
import java.time.Duration

internal class AccessAlerts(private val context: Context, private val clock: Clock) : AccessNotices {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    override fun show(alert: AccessAlert?) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (alert == null) {
            manager.cancel(Notifications.ACCESS_ALERT)
            prefs.edit().remove(POSTED).apply()
            return
        }
        if (prefs.getString(POSTED, null) == alert.key) return
        // Remembered only once shown: while notifications are off, a later check tries again.
        if (Notifications.post(context, Notifications.ACCESS_ALERT, notification(alert))) {
            prefs.edit().putString(POSTED, alert.key).apply()
        }
    }

    private fun notification(alert: AccessAlert): Notification {
        val (title, text) =
            when (alert) {
                AccessAlert.SignedOut -> {
                    "Sign in to Google Drive" to "New photos and backups wait until you do."
                }

                is AccessAlert.AccessLost -> {
                    val them = if (alert.folders.size == 1) "it" else "them"
                    "Can't open ${alert.folders.joinToString { "“$it”" }} in Drive" to
                        "Reconnect $them to keep $them up to date."
                }

                is AccessAlert.NotChecked -> {
                    val days = alert.since?.let { Duration.between(it, clock.instant()).toDays() }
                    "“${alert.folder}” hasn't updated ${days?.let { "in $it days" } ?: "yet"}" to
                        "Open Light View to see why."
                }
            }
        val open = Notifications.open(context, NotificationTap.HEALTH)
        return Notification
            .Builder(context, Notifications.PROBLEMS_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setAutoCancel(true)
            .apply {
                val action =
                    when (alert) {
                        AccessAlert.SignedOut -> "Sign in"
                        is AccessAlert.AccessLost -> "Reconnect"
                        is AccessAlert.NotChecked -> null
                    }
                if (action != null && open != null) addAction(Notification.Action.Builder(null, action, open).build())
            }.build()
    }

    private companion object {
        const val PREFS = "access_alerts"
        const val POSTED = "posted"
    }
}
