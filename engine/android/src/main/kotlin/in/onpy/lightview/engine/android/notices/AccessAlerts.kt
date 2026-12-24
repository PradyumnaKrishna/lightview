// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.notices

import android.app.Notification
import android.content.Context
import android.icu.text.ListFormatter
import `in`.onpy.lightview.engine.android.R
import `in`.onpy.lightview.engine.android.work.NotificationTap
import `in`.onpy.lightview.engine.library.connections.AccessAlert
import `in`.onpy.lightview.engine.library.connections.AccessNotices
import java.time.Clock
import java.time.Duration

internal class AccessAlerts(private val context: Context, private val clock: Clock) : AccessNotices {
    private val posted = PostedOnce(context, "access_alerts", Notifications.ACCESS_ALERT)

    override fun show(alert: AccessAlert?) {
        if (alert == null) posted.clear() else posted.post(alert.key) { notification(alert) }
    }

    private fun notification(alert: AccessAlert): Notification {
        val (title, text) =
            when (alert) {
                is AccessAlert.SignedOut -> {
                    val accounts = alert.accounts.takeIf { it.isNotEmpty() }
                    context.getString(R.string.lv_access_signed_out_title) to
                        (
                            accounts?.let {
                                context.getString(
                                    R.string.lv_access_signed_out_accounts,
                                    ListFormatter.getInstance().format(it),
                                )
                            } ?: context.getString(R.string.lv_access_signed_out_text)
                        )
                }

                is AccessAlert.AccessLost -> {
                    val names = alert.folders.map { context.getString(R.string.lv_access_lost_folder, it) }
                    context.getString(R.string.lv_access_lost_title, ListFormatter.getInstance().format(names)) to
                        context.plural(R.string.lv_access_lost_text_one, R.plurals.lv_access_lost_text, names.size)
                }

                is AccessAlert.NotChecked -> {
                    val days = alert.since?.let { Duration.between(it, clock.instant()).toDays().toInt() }
                    (
                        days?.let { context.plural(R.plurals.lv_access_not_checked_title, it, alert.folder) }
                            ?: context.getString(R.string.lv_access_not_checked_never, alert.folder)
                    ) to context.getString(R.string.lv_access_not_checked_text)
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
                        is AccessAlert.SignedOut -> context.getString(R.string.lv_access_sign_in)
                        is AccessAlert.AccessLost -> context.getString(R.string.lv_access_reconnect)
                        is AccessAlert.NotChecked -> null
                    }
                if (action != null && open != null) addAction(Notification.Action.Builder(null, action, open).build())
            }.build()
    }
}
