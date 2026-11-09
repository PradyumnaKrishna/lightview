// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.host

import android.content.Intent
import `in`.onpy.lightview.engine.android.work.NotificationTap
import `in`.onpy.lightview.host.device.DestinationMessage
import `in`.onpy.lightview.host.device.NavigationStreamHandler
import `in`.onpy.lightview.host.device.PigeonEventSink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.receiveAsFlow

/** A tap that starts the app arrives before Flutter listens, so destinations wait in a buffer. */
internal class NavigationHost(scope: CoroutineScope) : NavigationStreamHandler() {
    private val destinations = Channel<String>(Channel.BUFFERED)
    private val streaming = Streaming(scope)

    /** Takes the destination off [intent] so a recreation doesn't repeat it. */
    fun take(intent: Intent?) {
        val destination = intent?.getStringExtra(NotificationTap.EXTRA) ?: return
        intent.removeExtra(NotificationTap.EXTRA)
        destinations.trySend(destination)
    }

    override fun onListen(p0: Any?, sink: PigeonEventSink<DestinationMessage>) =
        streaming.start({
            destinations.receiveAsFlow().mapNotNull {
                when (it) {
                    NotificationTap.ACTIVITY -> DestinationMessage.ACTIVITY
                    NotificationTap.HEALTH -> DestinationMessage.HEALTH
                    NotificationTap.BACKUP -> DestinationMessage.BACKUP
                    else -> null
                }
            }
        }, sink::success) { sink.error("navigation", it.message, null) }

    override fun onCancel(p0: Any?) = streaming.stop()
}
