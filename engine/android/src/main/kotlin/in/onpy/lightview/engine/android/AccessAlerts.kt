// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import `in`.onpy.lightview.engine.android.work.NotificationTap
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.library.AccessAlert
import java.time.Clock
import java.time.Duration

internal class AccessAlerts(
    private val context: Context,
    private val db: CatalogDatabase,
    private val drive: DriveAccess,
    private val clock: Clock,
) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun check() {
        val alert =
            AccessAlert.of(
                signedIn = drive.account.value != null,
                walks =
                    db.runLogQueries
                        .lastCompleteWalks()
                        .executeAsList()
                        .map { it.display_name to it.finished_at },
                lost = db.scanRunQueries.accessLost().executeAsList(),
                now = clock.instant(),
            )
        val manager = context.getSystemService(NotificationManager::class.java)
        if (alert == null) {
            manager.cancel(Notifications.ACCESS_ALERT)
            prefs.edit().remove(POSTED).apply()
            return
        }
        if (prefs.getString(POSTED, null) == alert.key) return
        manager.notify(Notifications.ACCESS_ALERT, notification(alert))
        prefs.edit().putString(POSTED, alert.key).apply()
    }

    private fun notification(alert: AccessAlert): Notification {
        val (title, text) =
            when (alert) {
                AccessAlert.SignedOut -> {
                    "Sign in to Drive again" to "Light View can't check your library until you sign in."
                }

                is AccessAlert.AccessLost -> {
                    "Light View lost access to ${alert.folders.joinToString()}" to "Reconnect it to keep it current."
                }

                is AccessAlert.NotChecked -> {
                    val days = alert.since?.let { Duration.between(it, clock.instant()).toDays() }
                    "${alert.folder} hasn't been checked ${days?.let { "for $it days" } ?: "yet"}" to
                        "Open Light View to see what's holding it back."
                }
            }
        val open = Notifications.open(context, NotificationTap.HEALTH)
        return Notification
            .Builder(context, Notifications.problemsChannel(context))
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setAutoCancel(true)
            .apply {
                if (alert !is AccessAlert.NotChecked && open != null) {
                    addAction(Notification.Action.Builder(null, "Reconnect", open).build())
                }
            }.build()
    }

    private companion object {
        const val PREFS = "access_alerts"
        const val POSTED = "posted"
    }
}
