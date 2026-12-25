// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.host

import `in`.onpy.lightview.engine.system.status.LibraryStatus
import `in`.onpy.lightview.engine.system.status.SyncState
import `in`.onpy.lightview.engine.system.status.WaitReason
import `in`.onpy.lightview.engine.work.NetworkClass
import `in`.onpy.lightview.engine.work.StageId
import `in`.onpy.lightview.engine.work.Wait
import `in`.onpy.lightview.host.status.NetworkMessage
import `in`.onpy.lightview.host.status.PigeonEventSink
import `in`.onpy.lightview.host.status.StageMessage
import `in`.onpy.lightview.host.status.StageStatusMessage
import `in`.onpy.lightview.host.status.StatusMessage
import `in`.onpy.lightview.host.status.StatusStreamHandler
import `in`.onpy.lightview.host.status.SyncStateMessage
import `in`.onpy.lightview.host.status.WaitMessage
import `in`.onpy.lightview.host.status.WaitReasonMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

internal class StatusHost(scope: CoroutineScope, private val engine: EngineCalls) : StatusStreamHandler() {
    private val streaming = Streaming(scope)

    override fun onListen(p0: Any?, sink: PigeonEventSink<StatusMessage>) {
        // The same one each time the app is back in sight, so its generation tells what changed meanwhile.
        var library: Flow<LibraryStatus>? = null
        streaming.start(
            { (library ?: engine { status.library() }.also { library = it }).map { it.toMessage() } },
            sink::success,
            sink::error,
        )
    }

    override fun onCancel(p0: Any?) = streaming.stop()
}

private fun LibraryStatus.toMessage() =
    StatusMessage(
        state =
            when (state) {
                SyncState.SignedOut -> SyncStateMessage.SIGNED_OUT
                SyncState.Paused -> SyncStateMessage.PAUSED
                SyncState.StorageLow -> SyncStateMessage.STORAGE_LOW
                SyncState.Checking -> SyncStateMessage.CHECKING
                SyncState.ReadingDetails -> SyncStateMessage.READING_DETAILS
                SyncState.DownloadingPreviews -> SyncStateMessage.DOWNLOADING_PREVIEWS
                SyncState.Waiting -> SyncStateMessage.WAITING
                SyncState.UpToDate -> SyncStateMessage.UP_TO_DATE
            },
        waitingFor =
            when (waitingFor) {
                WaitReason.Charger -> WaitReasonMessage.CHARGER
                WaitReason.Wifi -> WaitReasonMessage.WIFI
                WaitReason.DailyLimit -> WaitReasonMessage.DAILY_LIMIT
                null -> null
            },
        detailsLeft = detailsLeft,
        previewsLeft = previewsLeft,
        thumbnailsLeft = thumbnailsLeft,
        tilesWaiting = tilesWaiting,
        lastCheck = lastCheck?.toEpochMilli(),
        nextCheck = nextCheck?.toEpochMilli(),
        usedTodayBytes = usedTodayBytes,
        needsOwner = needsOwner.toLong(),
        libraryGeneration = libraryGeneration,
        running = running?.toMessage(),
        active = active.map { it.toMessage() },
        stages = stages.map { StageStatusMessage(it.id.toMessage(), it.left?.toLong(), it.waiting?.toMessage()) },
        network =
            when (network) {
                NetworkClass.Unmetered -> NetworkMessage.UNMETERED
                NetworkClass.Metered -> NetworkMessage.METERED
                NetworkClass.Offline -> NetworkMessage.OFFLINE
            },
    )

// Translations only: Pigeon files can't share the engine's types.
private fun StageId.toMessage() =
    when (this) {
        StageId.Keys -> StageMessage.KEYS
        StageId.Choices -> StageMessage.CHOICES
        StageId.Walk -> StageMessage.WALK
        StageId.FetchDetails -> StageMessage.FETCH_DETAILS
        StageId.FetchPreviews -> StageMessage.FETCH_PREVIEWS
        StageId.Details -> StageMessage.DETAILS
        StageId.Derive -> StageMessage.DERIVE
        StageId.Previews -> StageMessage.PREVIEWS
        StageId.Upload -> StageMessage.UPLOAD
        StageId.Copy -> StageMessage.COPY
        StageId.Analysis -> StageMessage.ANALYSIS
        StageId.Tidy -> StageMessage.TIDY
    }

private fun Wait.toMessage() =
    when (this) {
        is Wait.Paused -> WaitMessage.PAUSED
        Wait.SignedOut -> WaitMessage.SIGNED_OUT
        Wait.StorageLow -> WaitMessage.STORAGE_LOW
        Wait.BatteryLow -> WaitMessage.BATTERY_LOW
        Wait.BatterySaver -> WaitMessage.BATTERY_SAVER
        Wait.Offline -> WaitMessage.OFFLINE
        Wait.Wifi -> WaitMessage.WIFI
        Wait.Charger -> WaitMessage.CHARGER
        is Wait.DailyLimit -> WaitMessage.DAILY_LIMIT
        Wait.NeedsPassphrase -> WaitMessage.NEEDS_PASSPHRASE
        Wait.SystemJob -> WaitMessage.SYSTEM_JOB
        Wait.Memory -> WaitMessage.MEMORY
        Wait.Hot -> WaitMessage.HOT
    }
