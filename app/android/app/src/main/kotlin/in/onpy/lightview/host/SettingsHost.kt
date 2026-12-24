// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.host

import `in`.onpy.lightview.engine.backup.file.BackupLevel
import `in`.onpy.lightview.engine.library.previews.PreviewScope
import `in`.onpy.lightview.engine.system.settings.EngineSettings
import `in`.onpy.lightview.engine.work.MobileData
import `in`.onpy.lightview.engine.work.NowAction
import `in`.onpy.lightview.engine.work.budget.DailyLimit
import `in`.onpy.lightview.host.settings.DailyLimitMessage
import `in`.onpy.lightview.host.settings.DataKindMessage
import `in`.onpy.lightview.host.settings.NowActionMessage
import `in`.onpy.lightview.host.settings.PauseKind
import `in`.onpy.lightview.host.settings.PigeonEventSink
import `in`.onpy.lightview.host.settings.PreviewScopeMessage
import `in`.onpy.lightview.host.settings.SetAnalysisWhileChargingOnlyMessage
import `in`.onpy.lightview.host.settings.SetBackupsWhileChargingOnlyMessage
import `in`.onpy.lightview.host.settings.SetDailyLimitMessage
import `in`.onpy.lightview.host.settings.SetFolderColumnsMessage
import `in`.onpy.lightview.host.settings.SetGroupByDateMessage
import `in`.onpy.lightview.host.settings.SetOnMobileMessage
import `in`.onpy.lightview.host.settings.SetOriginalCacheMessage
import `in`.onpy.lightview.host.settings.SetPauseMessage
import `in`.onpy.lightview.host.settings.SetPreviewScopeMessage
import `in`.onpy.lightview.host.settings.SetPreviewsWhileChargingOnlyMessage
import `in`.onpy.lightview.host.settings.SetSyncBackupMessage
import `in`.onpy.lightview.host.settings.SetTimelineColumnsMessage
import `in`.onpy.lightview.host.settings.SettingChangeMessage
import `in`.onpy.lightview.host.settings.SettingsApi
import `in`.onpy.lightview.host.settings.SettingsMessage
import `in`.onpy.lightview.host.settings.SettingsStreamHandler
import `in`.onpy.lightview.host.settings.SyncBackupMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.map
import java.time.Instant

internal class SettingsHost(private val scope: CoroutineScope, private val engine: EngineCalls) :
    SettingsStreamHandler(),
    SettingsApi {
    override suspend fun update(change: SettingChangeMessage) {
        if (change is SetPauseMessage) return pause(change)
        engine {
            settings.update { s ->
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
                        val onMobile = s.work.onMobile
                        s.copy(work = s.work.copy(onMobile = if (change.on) onMobile + kind else onMobile - kind))
                    }

                    is SetPreviewsWhileChargingOnlyMessage -> {
                        s.copy(work = s.work.copy(mastersWhileChargingOnly = change.on))
                    }

                    is SetBackupsWhileChargingOnlyMessage -> {
                        s.copy(work = s.work.copy(backupsWhileChargingOnly = change.on))
                    }

                    is SetAnalysisWhileChargingOnlyMessage -> {
                        s.copy(work = s.work.copy(analysisWhileChargingOnly = change.on))
                    }

                    is SetPreviewScopeMessage -> {
                        s.copy(previewScope = change.scope.toEngine())
                    }

                    is SetPauseMessage -> {
                        error("handled by pause()")
                    }

                    is SetOriginalCacheMessage -> {
                        s.copy(originalCacheBytes = change.bytes)
                    }

                    is SetGroupByDateMessage -> {
                        s.copy(groupByDate = change.on)
                    }

                    is SetFolderColumnsMessage -> {
                        s.copy(folderColumns = change.columns.toInt())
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

    private suspend fun pause(change: SetPauseMessage) {
        val until = change.until?.takeIf { change.pause == PauseKind.UNTIL }?.let(Instant::ofEpochMilli)
        engine { if (change.pause == PauseKind.RUNNING) settings.resume() else settings.pause(until) }
    }

    override suspend fun mobileConsentNeeded(action: NowActionMessage): List<DataKindMessage> =
        engine {
            now.mobileConsentNeeded(
                when (action) {
                    NowActionMessage.CHECK -> NowAction.Check
                    NowActionMessage.READ_DETAILS -> NowAction.ReadDetails
                    NowActionMessage.DOWNLOAD_PREVIEWS -> NowAction.DownloadPreviews
                    NowActionMessage.SYNC -> NowAction.Sync
                },
            )
        }.map { it.toMessage() }

    private val streaming = Streaming(scope)

    override fun onListen(p0: Any?, sink: PigeonEventSink<SettingsMessage>) =
        streaming.start({ engine { settings.flow.map { it.toMessage() } } }, sink::success, sink::error)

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
        onMobile = work.onMobile.sorted().map { it.toMessage() },
        previewsWhileChargingOnly = work.mastersWhileChargingOnly,
        backupsWhileChargingOnly = work.backupsWhileChargingOnly,
        analysisWhileChargingOnly = work.analysisWhileChargingOnly,
        previewScope =
            when (previewScope) {
                PreviewScope.All -> PreviewScopeMessage.ALL
                PreviewScope.LastYear -> PreviewScopeMessage.LAST_YEAR
                PreviewScope.Opened -> PreviewScopeMessage.OPENED_ONLY
            },
        pause =
            when {
                !work.downloadsPaused -> PauseKind.RUNNING
                work.pausedUntil != null -> PauseKind.UNTIL
                else -> PauseKind.INDEFINITELY
            },
        pausedUntil = work.pausedUntil?.toEpochMilli(),
        originalCacheBytes = originalCacheBytes,
        groupByDate = groupByDate,
        timelineColumns = timelineColumns?.toLong(),
        folderColumns = folderColumns?.toLong(),
        syncBackup =
            when (syncBackup) {
                BackupLevel.Data -> SyncBackupMessage.DATA
                BackupLevel.Details -> SyncBackupMessage.DETAILS
                BackupLevel.Complete -> SyncBackupMessage.COMPLETE
            },
    )

private fun DataKindMessage.toEngine() =
    when (this) {
        DataKindMessage.OPENED -> MobileData.Originals
        DataKindMessage.CHECK -> MobileData.Indexing
        DataKindMessage.PREVIEWS -> MobileData.Previews
        DataKindMessage.BACKUP -> MobileData.Backups
    }

private fun MobileData.toMessage() =
    when (this) {
        MobileData.Originals -> DataKindMessage.OPENED
        MobileData.Indexing -> DataKindMessage.CHECK
        MobileData.Previews -> DataKindMessage.PREVIEWS
        MobileData.Backups -> DataKindMessage.BACKUP
    }

private fun PreviewScopeMessage.toEngine() =
    when (this) {
        PreviewScopeMessage.ALL -> PreviewScope.All
        PreviewScopeMessage.LAST_YEAR -> PreviewScope.LastYear
        PreviewScopeMessage.OPENED_ONLY -> PreviewScope.Opened
    }
