// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.notices

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.NotificationManager.IMPORTANCE_DEFAULT
import android.app.NotificationManager.IMPORTANCE_LOW
import android.app.PendingIntent
import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.core.app.NotificationManagerCompat
import `in`.onpy.lightview.engine.android.R
import `in`.onpy.lightview.engine.android.work.NotificationTap
import java.text.NumberFormat

internal object Notifications {
    const val WORK = 1

    const val ACCESS_ALERT = 2

    // 3, 6 and 7 were used by older builds.
    const val SYNC_PROBLEM = 4

    const val MODEL_DOWNLOAD = 5

    const val PHONE_ACCESS = 8

    const val FIRST_MILESTONE = 10

    const val FIRST_DOWNLOAD = 100

    const val WORK_CHANNEL = "lightview.work"
    const val PROBLEMS_CHANNEL = "lightview.problems"
    const val TRANSFERS_CHANNEL = "lightview.downloads"
    const val DONE_CHANNEL = "lightview.done"

    @Volatile private var created = false

    /**
     * Before the first notification: Android refuses a job's notification on a channel that doesn't exist.
     * [again] creates them even if this process did: an existing channel then only takes the new name.
     */
    fun createChannels(context: Context, again: Boolean = false) {
        if (created && !again) return
        val manager = context.getSystemService(NotificationManager::class.java)

        fun channel(id: String, name: Int, importance: Int) =
            NotificationChannel(id, context.getString(name), importance)
        manager.createNotificationChannels(
            listOf(
                // Default importance for the status bar icon, but silent: it updates for hours.
                channel(WORK_CHANNEL, R.string.lv_notification_channel_work, IMPORTANCE_DEFAULT).apply {
                    setSound(null, null)
                    enableVibration(false)
                },
                channel(PROBLEMS_CHANNEL, R.string.lv_notification_channel_problems, IMPORTANCE_DEFAULT),
                channel(TRANSFERS_CHANNEL, R.string.lv_notification_channel_transfers, IMPORTANCE_LOW),
                channel(DONE_CHANNEL, R.string.lv_notification_channel_done, IMPORTANCE_LOW),
            ),
        )
        // Older builds' channels for backups to a file.
        OLD_CHANNELS.forEach(manager::deleteNotificationChannel)
        created = true
    }

    /** Renames the channels when the language changes; a process started later names them in its own. */
    fun followLocale(context: Context) {
        var seen = context.resources.configuration.locales
        context.registerComponentCallbacks(
            object : ComponentCallbacks {
                override fun onConfigurationChanged(config: Configuration) {
                    if (config.locales == seen) return
                    seen = config.locales
                    createChannels(context, again = true)
                }

                override fun onLowMemory() = Unit
            },
        )
    }

    // False when not posted, so a poster that remembers what it posted doesn't remember this one.
    fun post(context: Context, id: Int, notification: Notification): Boolean {
        createChannels(context)
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(notification.channelId)?.importance == NotificationManager.IMPORTANCE_NONE) {
            return false
        }
        // Allowed a moment ago and taken back since: not posted, as when off.
        return try {
            manager.notify(id, notification)
            true
        } catch (_: SecurityException) {
            false
        }
    }

    // Each destination has its own request code, so one notification's tap never replaces another's.
    fun open(context: Context, destination: String?): PendingIntent? =
        context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
            if (destination != null) it.putExtra(NotificationTap.EXTRA, destination)
            PendingIntent.getActivity(
                context,
                destination?.hashCode() ?: 0,
                it,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }

    private val OLD_CHANNELS = listOf("lightview.backups", "lightview.sync")
}

/** [count] is always `%1$s`, written as the locale writes numbers; [more] follow it. */
internal fun Context.plural(
    @PluralsRes id: Int,
    count: Int,
    vararg more: Any,
): String = resources.getQuantityString(id, count, NumberFormat.getIntegerInstance().format(count), *more)

// English hides the number for exactly one ("the photo"); a language whose "one" covers 21 too needs it.
internal fun Context.plural(
    @StringRes one: Int,
    @PluralsRes other: Int,
    count: Int,
): String = if (count == 1) getString(one) else plural(other, count)
