// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.host

import `in`.onpy.lightview.engine.android.EngineSettings
import `in`.onpy.lightview.engine.android.LightViewEngine
import `in`.onpy.lightview.engine.android.PreviewScope
import `in`.onpy.lightview.engine.backup.BackupLevel
import `in`.onpy.lightview.engine.budget.DailyLimit
import `in`.onpy.lightview.engine.pipeline.DataKind
import `in`.onpy.lightview.engine.pipeline.NowAction
import `in`.onpy.lightview.engine.sync.BackupEvery
import `in`.onpy.lightview.host.settings.BackupEveryMessage
import `in`.onpy.lightview.host.settings.DailyLimitMessage
import `in`.onpy.lightview.host.settings.DataKindMessage
import `in`.onpy.lightview.host.settings.NowActionMessage
import `in`.onpy.lightview.host.settings.PauseKind
import `in`.onpy.lightview.host.settings.PigeonEventSink
import `in`.onpy.lightview.host.settings.PreviewScopeMessage
import `in`.onpy.lightview.host.settings.SetAnalysisWhileChargingOnlyMessage
import `in`.onpy.lightview.host.settings.SetBackupsWhileChargingOnlyMessage
import `in`.onpy.lightview.host.settings.SetDailyLimitMessage
import `in`.onpy.lightview.host.settings.SetGroupByDateMessage
import `in`.onpy.lightview.host.settings.SetOnMobileMessage
import `in`.onpy.lightview.host.settings.SetOriginalCacheMessage
import `in`.onpy.lightview.host.settings.SetPauseMessage
import `in`.onpy.lightview.host.settings.SetPreviewScopeMessage
import `in`.onpy.lightview.host.settings.SetPreviewsWhileChargingOnlyMessage
import `in`.onpy.lightview.host.settings.SetRecentPeopleMessage
import `in`.onpy.lightview.host.settings.SetSyncBackupMessage
import `in`.onpy.lightview.host.settings.SetTimelineColumnsMessage
import `in`.onpy.lightview.host.settings.SetWhosWhoClosedMessage
import `in`.onpy.lightview.host.settings.SettingChangeMessage
import `in`.onpy.lightview.host.settings.SettingsApi
import `in`.onpy.lightview.host.settings.SettingsMessage
import `in`.onpy.lightview.host.settings.SettingsStreamHandler
import `in`.onpy.lightview.host.settings.SyncBackupMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.time.Instant

/** Settings over contract v2: maps messages only; the engine owns every rule. */
internal class SettingsHost(private val scope: CoroutineScope, private val engine: () -> LightViewEngine) :
    SettingsStreamHandler(),
    SettingsApi {
    override suspend fun update(change: SettingChangeMessage) {
        withContext(Dispatchers.IO) {
            engine().updateSettings { s ->
                when (change) {
                    is SetDailyLimitMessage -> {
                        s.copy(
                            dailyLimit =
                                when (change.limit) {
                                    DailyLimitMessage.ONE_GB -> DailyLimit.OneGb
                                    DailyLimitMessage.FIVE_GB -> DailyLimit.FiveGb
                                    DailyLimitMessage.TEN_GB -> DailyLimit.TenGb
                                    DailyLimitMessage.NOT_SET -> DailyLimit.NotSet
                                },
                        )
                    }

                    is SetOnMobileMessage -> {
                        val kind = change.kind.toEngine()
                        s.copy(onMobile = if (change.on) s.onMobile + kind else s.onMobile - kind)
                    }

                    is SetPreviewsWhileChargingOnlyMessage -> {
                        s.copy(mastersWhileChargingOnly = change.on)
                    }

                    is SetBackupsWhileChargingOnlyMessage -> {
                        s.copy(backupsWhileChargingOnly = change.on)
                    }

                    is SetWhosWhoClosedMessage -> {
                        s.copy(whosWhoClosed = change.closed)
                    }

                    is SetRecentPeopleMessage -> {
                        s.copy(recentPeople = change.people)
                    }

                    is SetAnalysisWhileChargingOnlyMessage -> {
                        s.copy(analysisWhileChargingOnly = change.on)
                    }

                    is SetPreviewScopeMessage -> {
                        s.copy(previewScope = change.scope.toEngine())
                    }

                    is SetPauseMessage -> {
                        s.copy(
                            downloadsPaused = change.pause != PauseKind.RUNNING,
                            pausedUntil =
                                change.until?.takeIf { change.pause == PauseKind.UNTIL }?.let(
                                    Instant::ofEpochMilli,
                                ),
                        )
                    }

                    is SetOriginalCacheMessage -> {
                        s.copy(originalCacheBytes = change.bytes)
                    }

                    is SetGroupByDateMessage -> {
                        s.copy(groupByDate = change.on)
                    }

                    is SetTimelineColumnsMessage -> {
                        s.copy(timelineColumns = change.columns.toInt())
                    }

                    is SetSyncBackupMessage -> {
                        s.copy(
                            syncBackup =
                                when (change.value) {
                                    SyncBackupMessage.DATA -> BackupLevel.Data
                                    SyncBackupMessage.DETAILS -> BackupLevel.Details
                                    SyncBackupMessage.COMPLETE -> BackupLevel.Complete
                                },
                        )
                    }
                }
            }
        }
    }

    override suspend fun mobileConsentNeeded(action: NowActionMessage): List<DataKindMessage> =
        engine()
            .mobileConsentNeeded(
                when (action) {
                    NowActionMessage.CHECK -> NowAction.Check
                    NowActionMessage.READ_DETAILS -> NowAction.ReadDetails
                    NowActionMessage.DOWNLOAD_PREVIEWS -> NowAction.DownloadPreviews
                    NowActionMessage.SYNC -> NowAction.Sync
                },
            ).map { it.toMessage() }

    private val streaming = Streaming(scope)

    override fun onListen(p0: Any?, sink: PigeonEventSink<SettingsMessage>) =
        streaming.start({
            engine().settingsChanges().map { it.toMessage() }
        }, sink::success) { sink.error("engine", it.message, null) }

    override fun onCancel(p0: Any?) = streaming.stop()
}

internal fun EngineSettings.toMessage() =
    SettingsMessage(
        dailyLimit =
            when (dailyLimit) {
                DailyLimit.OneGb -> DailyLimitMessage.ONE_GB
                DailyLimit.FiveGb -> DailyLimitMessage.FIVE_GB
                DailyLimit.TenGb -> DailyLimitMessage.TEN_GB
                DailyLimit.NotSet -> DailyLimitMessage.NOT_SET
            },
        onMobile = onMobile.sorted().map { it.toMessage() },
        previewsWhileChargingOnly = mastersWhileChargingOnly,
        backupsWhileChargingOnly = backupsWhileChargingOnly,
        analysisWhileChargingOnly = analysisWhileChargingOnly,
        whosWhoClosed = whosWhoClosed,
        recentPeople = recentPeople,
        previewScope =
            when (previewScope) {
                PreviewScope.All -> PreviewScopeMessage.ALL
                PreviewScope.LastYear -> PreviewScopeMessage.LAST_YEAR
                PreviewScope.Opened -> PreviewScopeMessage.OPENED_ONLY
            },
        pause =
            when {
                !downloadsPaused -> PauseKind.RUNNING
                pausedUntil != null -> PauseKind.UNTIL
                else -> PauseKind.INDEFINITELY
            },
        pausedUntil = pausedUntil?.toEpochMilli(),
        workInForeground = workInForeground,
        originalCacheBytes = originalCacheBytes,
        groupByDate = groupByDate,
        timelineColumns = timelineColumns?.toLong(),
        syncBackup =
            when (syncBackup) {
                BackupLevel.Data -> SyncBackupMessage.DATA
                BackupLevel.Details -> SyncBackupMessage.DETAILS
                BackupLevel.Complete -> SyncBackupMessage.COMPLETE
            },
        backupEvery =
            when (backupEvery) {
                BackupEvery.Daily -> BackupEveryMessage.DAILY
                BackupEvery.Weekly -> BackupEveryMessage.WEEKLY
            },
    )

private fun DataKindMessage.toEngine() =
    when (this) {
        DataKindMessage.OPENED -> DataKind.Opened
        DataKindMessage.CHECK -> DataKind.Check
        DataKindMessage.DETAILS -> DataKind.Details
        DataKindMessage.PREVIEWS -> DataKind.Previews
        DataKindMessage.BACKUP -> DataKind.Backup
    }

private fun DataKind.toMessage() =
    when (this) {
        DataKind.Opened -> DataKindMessage.OPENED
        DataKind.Check -> DataKindMessage.CHECK
        DataKind.Details -> DataKindMessage.DETAILS
        DataKind.Previews -> DataKindMessage.PREVIEWS
        DataKind.Backup -> DataKindMessage.BACKUP
    }

private fun PreviewScopeMessage.toEngine() =
    when (this) {
        PreviewScopeMessage.ALL -> PreviewScope.All
        PreviewScopeMessage.LAST_YEAR -> PreviewScope.LastYear
        PreviewScopeMessage.OPENED_ONLY -> PreviewScope.Opened
    }
