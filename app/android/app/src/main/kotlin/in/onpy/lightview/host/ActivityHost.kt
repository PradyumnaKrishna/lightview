// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.host

import `in`.onpy.lightview.engine.android.LightViewEngine
import `in`.onpy.lightview.engine.source.Cause
import `in`.onpy.lightview.engine.work.Activity
import `in`.onpy.lightview.host.device.ActivityMessage
import `in`.onpy.lightview.host.device.ActivityStreamHandler
import `in`.onpy.lightview.host.device.PigeonEventSink
import `in`.onpy.lightview.host.device.WorkDoneMessage
import `in`.onpy.lightview.host.device.WorkNowMessage
import `in`.onpy.lightview.host.device.WorkResultMessage
import `in`.onpy.lightview.host.device.WorkStageMessage
import `in`.onpy.lightview.host.device.WorkWhyMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.map

/**
 * What the engine is doing now and finished lately, over contract v2: pushed as it
 * changes ([Activity.changes]), for the Activity page and the viewer's download progress.
 */
internal class ActivityHost(scope: CoroutineScope, private val engine: () -> LightViewEngine) :
    ActivityStreamHandler() {
    private val streaming = Streaming(scope)

    override fun onListen(p0: Any?, sink: PigeonEventSink<ActivityMessage>) =
        streaming.start({
            engine().activity.changes().map { it.toMessage() }
        }, sink::success) { sink.error("engine", it.message, null) }

    override fun onCancel(p0: Any?) = streaming.stop()
}

private fun Activity.Snapshot.toMessage() =
    ActivityMessage(
        now =
            inFlight.map {
                WorkNowMessage(
                    stage = it.stage.toMessage(),
                    itemId = it.assetId,
                    name = it.name,
                    bytes = it.bytesRead,
                    total = it.totalBytes,
                    startedMs = it.startedAt.toEpochMilli(),
                )
            },
        recent =
            recent.map {
                WorkDoneMessage(
                    name = it.work.name,
                    result =
                        when (it.outcome) {
                            Activity.Outcome.Done -> WorkResultMessage.DONE
                            Activity.Outcome.Failed -> WorkResultMessage.FAILED
                            Activity.Outcome.Stopped -> WorkResultMessage.STOPPED
                        },
                    at = it.finishedAt.toEpochMilli(),
                    why = it.why?.toMessage(),
                )
            },
    )

private fun Activity.Why.toMessage() =
    when (this) {
        is Activity.Why.Source -> {
            when (cause) {
                Cause.Offline -> WorkWhyMessage.OFFLINE
                Cause.SignedOut -> WorkWhyMessage.SIGNED_OUT
                Cause.NoPermission -> WorkWhyMessage.NO_PERMISSION
                Cause.NoSpace -> WorkWhyMessage.NO_SPACE
                Cause.Unreadable -> WorkWhyMessage.UNREADABLE
                Cause.Unknown -> WorkWhyMessage.UNKNOWN
            }
        }

        Activity.Why.DailyLimit -> {
            WorkWhyMessage.DAILY_LIMIT
        }

        Activity.Why.DetailsUnreadable -> {
            WorkWhyMessage.DETAILS_UNREADABLE
        }

        Activity.Why.Undecodable -> {
            WorkWhyMessage.UNDECODABLE
        }
    }

private fun Activity.Stage.toMessage() =
    when (this) {
        Activity.Stage.Listing -> WorkStageMessage.LISTING
        Activity.Stage.Details -> WorkStageMessage.READING_DETAILS
        Activity.Stage.Preview -> WorkStageMessage.DOWNLOADING_PREVIEW
        Activity.Stage.Opening -> WorkStageMessage.OPENING
        Activity.Stage.Analysis -> WorkStageMessage.ANALYSING
    }
