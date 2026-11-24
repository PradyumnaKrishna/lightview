// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/backup.dart';
import '../../domain/models/settings.dart';
import 'clients.dart';
import 'pigeon/settings.g.dart' as pigeon;

/// The engine's settings over contract v2.
class PigeonSettings implements SettingsClient {
  /// [api] is the generated one; tests pass a fake.
  PigeonSettings([pigeon.SettingsApi? api]) : _settings = api ?? pigeon.SettingsApi();

  final pigeon.SettingsApi _settings;

  @override
  Stream<AppSettings> settings() => pigeon.settings().map(
    (m) => AppSettings(
      dailyLimit: switch (m.dailyLimit) {
        pigeon.DailyLimitMessage.oneGb => DailyLimit.oneGb,
        pigeon.DailyLimitMessage.fiveGb => DailyLimit.fiveGb,
        pigeon.DailyLimitMessage.tenGb => DailyLimit.tenGb,
        pigeon.DailyLimitMessage.notSet => DailyLimit.notSet,
      },
      onMobile: {for (final kind in m.onMobile) _kind(kind)},
      previewsWhileChargingOnly: m.previewsWhileChargingOnly,
      backupsWhileChargingOnly: m.backupsWhileChargingOnly,
      analysisWhileChargingOnly: m.analysisWhileChargingOnly,
      whosWhoClosed: m.whosWhoClosed,
      recentPeople: m.recentPeople,
      previewScope: switch (m.previewScope) {
        pigeon.PreviewScopeMessage.all => PreviewScope.all,
        pigeon.PreviewScopeMessage.lastYear => PreviewScope.lastYear,
        pigeon.PreviewScopeMessage.openedOnly => PreviewScope.openedOnly,
      },
      pause: switch (m.pause) {
        pigeon.PauseKind.running => const Running(),
        pigeon.PauseKind.until => PausedUntil(_time(m.pausedUntil)!),
        pigeon.PauseKind.indefinitely => const PausedIndefinitely(),
      },
      workInForeground: m.workInForeground,
      originalCacheBytes: m.originalCacheBytes,
      groupByDate: m.groupByDate,
      timelineColumns: m.timelineColumns,
      syncBackup: switch (m.syncBackup) {
        pigeon.SyncBackupMessage.data => BackupLevel.data,
        pigeon.SyncBackupMessage.details => BackupLevel.details,
        pigeon.SyncBackupMessage.complete => BackupLevel.complete,
      },
      backupEvery: switch (m.backupEvery) {
        pigeon.BackupEveryMessage.daily => BackupEvery.daily,
        pigeon.BackupEveryMessage.weekly => BackupEvery.weekly,
      },
    ),
  );

  @override
  Future<void> updateSettings(SettingChange change) => _settings.update(switch (change) {
    SetDailyLimit(:final limit) => pigeon.SetDailyLimitMessage(
      limit: switch (limit) {
        DailyLimit.oneGb => pigeon.DailyLimitMessage.oneGb,
        DailyLimit.fiveGb => pigeon.DailyLimitMessage.fiveGb,
        DailyLimit.tenGb => pigeon.DailyLimitMessage.tenGb,
        DailyLimit.notSet => pigeon.DailyLimitMessage.notSet,
      },
    ),
    SetOnMobile(:final kind, :final on) => pigeon.SetOnMobileMessage(kind: _kindMessage(kind), on: on),
    SetPreviewsWhileChargingOnly(:final on) => pigeon.SetPreviewsWhileChargingOnlyMessage(on: on),
    SetBackupsWhileChargingOnly(:final on) => pigeon.SetBackupsWhileChargingOnlyMessage(on: on),
    SetAnalysisWhileChargingOnly(:final on) => pigeon.SetAnalysisWhileChargingOnlyMessage(on: on),
    SetWhosWhoClosed() => pigeon.SetWhosWhoClosedMessage(closed: true),
    SetRecentPeople(:final people) => pigeon.SetRecentPeopleMessage(people: people),
    SetPreviewScope(:final scope) => pigeon.SetPreviewScopeMessage(
      scope: switch (scope) {
        PreviewScope.all => pigeon.PreviewScopeMessage.all,
        PreviewScope.lastYear => pigeon.PreviewScopeMessage.lastYear,
        PreviewScope.openedOnly => pigeon.PreviewScopeMessage.openedOnly,
      },
    ),
    SetPause(pause: Running()) => pigeon.SetPauseMessage(pause: pigeon.PauseKind.running),
    SetPause(pause: PausedUntil(:final until)) => pigeon.SetPauseMessage(
      pause: pigeon.PauseKind.until,
      until: until.millisecondsSinceEpoch,
    ),
    SetPause(pause: PausedIndefinitely()) => pigeon.SetPauseMessage(pause: pigeon.PauseKind.indefinitely),
    SetOriginalCache(:final bytes) => pigeon.SetOriginalCacheMessage(bytes: bytes),
    SetGroupByDate(:final on) => pigeon.SetGroupByDateMessage(on: on),
    SetTimelineColumns(:final columns) => pigeon.SetTimelineColumnsMessage(columns: columns),
    SetSyncBackup(:final level) => pigeon.SetSyncBackupMessage(
      value: switch (level) {
        BackupLevel.data => pigeon.SyncBackupMessage.data,
        BackupLevel.details => pigeon.SyncBackupMessage.details,
        BackupLevel.complete => pigeon.SyncBackupMessage.complete,
      },
    ),
  });

  @override
  Future<Set<DataKind>> mobileConsentNeeded(NowAction action) async => {
    for (final kind in await _settings.mobileConsentNeeded(switch (action) {
      NowAction.check => pigeon.NowActionMessage.check,
      NowAction.readDetails => pigeon.NowActionMessage.readDetails,
      NowAction.downloadPreviews => pigeon.NowActionMessage.downloadPreviews,
      NowAction.sync => pigeon.NowActionMessage.sync,
    }))
      _kind(kind),
  };

  static DataKind _kind(pigeon.DataKindMessage m) => switch (m) {
    pigeon.DataKindMessage.opened => DataKind.opened,
    pigeon.DataKindMessage.check => DataKind.check,
    pigeon.DataKindMessage.details => DataKind.details,
    pigeon.DataKindMessage.previews => DataKind.previews,
    pigeon.DataKindMessage.backup => DataKind.backup,
  };

  static pigeon.DataKindMessage _kindMessage(DataKind k) => switch (k) {
    DataKind.opened => pigeon.DataKindMessage.opened,
    DataKind.check => pigeon.DataKindMessage.check,
    DataKind.details => pigeon.DataKindMessage.details,
    DataKind.previews => pigeon.DataKindMessage.previews,
    DataKind.backup => pigeon.DataKindMessage.backup,
  };

  static DateTime? _time(int? millis) => millis == null ? null : DateTime.fromMillisecondsSinceEpoch(millis);
}
