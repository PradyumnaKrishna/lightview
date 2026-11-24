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

/// Hotspots and metered Wi-Fi count as mobile data. Syncing collections has no switch: it is a
/// few KB and runs on any network.
enum DataKind {
  /// Photos the user opens, views in full or shares.
  opened,

  /// Checking for new photos: listing folders.
  check,

  /// Reading photo details.
  details,

  /// Downloading previews.
  previews,

  /// Backing up details and previews to Drive.
  backup,
}

/// Work the user starts now that may ask "Use mobile data?" first
/// ([SettingsClient.mobileConsentNeeded]).
enum NowAction {
  /// Check now, a folder or all: folders listed, then details read.
  check,

  /// Read details now, without listing folders again.
  readDetails,

  /// Download previews now.
  downloadPreviews,

  /// Sync now: collections, then what this device backs up and fetches.
  sync,
}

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
    required this.onMobile,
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
    this.analysisWhileChargingOnly = true,
    this.whosWhoClosed = false,
    this.recentPeople = const [],
  });

  static const gb = 1000000000;

  final DailyLimit dailyLimit;

  final Set<DataKind> onMobile;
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

  /// Smart features analyse photos only while charging; on by default.
  final bool analysisWhileChargingOnly;

  /// The user closed People's Who's who? card for good.
  final bool whosWhoClosed;

  /// The people last picked in People's picker, latest first: its Recent row.
  final List<String> recentPeople;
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

/// One mobile-data switch: [kind] may use mobile data when [on].
final class SetOnMobile extends SettingChange {
  const SetOnMobile(this.kind, {required this.on});
  final DataKind kind;
  final bool on;
}

final class SetPreviewsWhileChargingOnly extends SettingChange {
  const SetPreviewsWhileChargingOnly(this.on);
  final bool on;
}

final class SetBackupsWhileChargingOnly extends SettingChange {
  const SetBackupsWhileChargingOnly(this.on);
  final bool on;
}

/// Closes People's Who's who? card for good.
final class SetWhosWhoClosed extends SettingChange {
  const SetWhosWhoClosed();
}

/// The picker's Recent row is now [people], latest first.
final class SetRecentPeople extends SettingChange {
  const SetRecentPeople(this.people);
  final List<String> people;
}

/// Smart features analyse photos only while charging when [on].
final class SetAnalysisWhileChargingOnly extends SettingChange {
  const SetAnalysisWhileChargingOnly(this.on);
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

/// [columns] is positive.
final class SetTimelineColumns extends SettingChange {
  const SetTimelineColumns(this.columns);
  final int columns;
}
