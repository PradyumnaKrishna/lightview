// SPDX-License-Identifier: GPL-3.0-or-later
import 'backup.dart';

/// [notSet] limits nothing. Opening a photo is never limited.
enum DailyLimit {
  oneGb(AppSettings.gb),
  fiveGb(5 * AppSettings.gb),
  tenGb(10 * AppSettings.gb),
  notSet(null);

  const DailyLimit(this.bytes);

  /// Null for [notSet].
  final int? bytes;
}

/// What mobile data may be used for.
enum MobileData { never, openedOnly, everything }

/// Which photos get a preview downloaded ahead of being opened.
enum PreviewScope { all, lastYear, openedOnly }

/// Whether background downloads run. The engine ends a [PausedUntil] by itself.
sealed class Pause {
  const Pause();
}

final class Running extends Pause {
  const Running();
}

final class PausedUntil extends Pause {
  const PausedUntil(this.until);
  final DateTime until;
}

final class PausedIndefinitely extends Pause {
  const PausedIndefinitely();
}

/// The engine is the one writer of these and owns their defaults.
class AppSettings {
  const AppSettings({
    required this.dailyLimit,
    required this.mobileData,
    required this.previewsWhileChargingOnly,
    required this.backupsWhileChargingOnly,
    required this.previewScope,
    required this.pause,
    required this.workInForeground,
    required this.originalCacheBytes,
    required this.groupByDate,
    required this.syncBackup,
    this.backupEvery = BackupEvery.daily,
    this.timelineColumns,
  });

  static const gb = 1000000000;

  final DailyLimit dailyLimit;
  final MobileData mobileData;
  final bool previewsWhileChargingOnly;

  /// Choices sync isn't affected.
  final bool backupsWhileChargingOnly;
  final PreviewScope previewScope;
  final Pause pause;
  final bool workInForeground;

  /// 0 keeps only the original being viewed.
  final int originalCacheBytes;

  final bool groupByDate;

  /// null for the default at the screen's width.
  final int? timelineColumns;

  final BackupLevel syncBackup;

  /// How often a dated copy of the library is saved to Drive while sync is on.
  final BackupEvery backupEvery;
}

enum BackupEvery { daily, weekly }

/// One setting changed: sent alone, so two quick changes never undo each other and the
/// engine's own changes (a pause ending) are never written back stale.
sealed class SettingChange {
  const SettingChange();
}

final class SetDailyLimit extends SettingChange {
  const SetDailyLimit(this.limit);
  final DailyLimit limit;
}

final class SetMobileData extends SettingChange {
  const SetMobileData(this.value);
  final MobileData value;
}

final class SetPreviewsWhileChargingOnly extends SettingChange {
  const SetPreviewsWhileChargingOnly(this.on);
  final bool on;
}

final class SetBackupsWhileChargingOnly extends SettingChange {
  const SetBackupsWhileChargingOnly(this.on);
  final bool on;
}

final class SetPreviewScope extends SettingChange {
  const SetPreviewScope(this.scope);
  final PreviewScope scope;
}

final class SetPause extends SettingChange {
  const SetPause(this.pause);
  final Pause pause;
}

final class SetWorkInForeground extends SettingChange {
  const SetWorkInForeground(this.on);
  final bool on;
}

final class SetOriginalCache extends SettingChange {
  const SetOriginalCache(this.bytes);
  final int bytes;
}

final class SetGroupByDate extends SettingChange {
  const SetGroupByDate(this.on);
  final bool on;
}

final class SetSyncBackup extends SettingChange {
  const SetSyncBackup(this.level);
  final BackupLevel level;
}

final class SetBackupEvery extends SettingChange {
  const SetBackupEvery(this.every);
  final BackupEvery every;
}

/// [columns] is positive.
final class SetTimelineColumns extends SettingChange {
  const SetTimelineColumns(this.columns);
  final int columns;
}
