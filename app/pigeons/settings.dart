// SPDX-License-Identifier: GPL-3.0-or-later
//
// Contract v2: the user's settings. Regenerate: dart run pigeon --input pigeons/settings.dart
import 'package:pigeon/pigeon.dart';

@ConfigurePigeon(
  PigeonOptions(
    dartOut: 'lib/infrastructure/engine/pigeon/settings.g.dart',
    kotlinOut: 'android/app/src/main/kotlin/in/onpy/lightview/host/settings/Settings.g.kt',
    // `in` is a Kotlin keyword; Pigeon writes the package verbatim.
    kotlinOptions: KotlinOptions(package: '`in`.onpy.lightview.host.settings'),
    copyrightHeader: 'pigeons/copyright.txt',
  ),
)
/// Syncing choices has no switch and runs on any network.
enum DataKindMessage { opened, check, details, previews, backup }

enum NowActionMessage { check, readDetails, downloadPreviews, sync }

enum DailyLimitMessage { oneGb, fiveGb, tenGb, notSet }

enum PreviewScopeMessage { all, lastYear, openedOnly }

enum PauseKind { running, until, indefinitely }

/// Named like a backup's level; [data] is choices alone.
enum SyncBackupMessage { data, details, complete }

enum BackupEveryMessage { daily, weekly }

/// The user's settings as the engine holds them.
class SettingsMessage {
  SettingsMessage({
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
    required this.backupEvery,
    required this.analysisWhileChargingOnly,
    required this.whosWhoClosed,
    required this.recentPeople,
  });

  DailyLimitMessage dailyLimit;

  /// Hotspots and metered Wi-Fi count as mobile data.
  List<DataKindMessage> onMobile;
  bool previewsWhileChargingOnly;

  /// Choices sync isn't affected.
  bool backupsWhileChargingOnly;
  PreviewScopeMessage previewScope;
  PauseKind pause;

  /// Epoch millis, set with [PauseKind.until].
  int? pausedUntil;
  bool workInForeground;
  int originalCacheBytes;

  /// The timeline groups under day and month headings.
  bool groupByDate;

  /// Null for the default at the screen's width.
  int? timelineColumns;

  SyncBackupMessage syncBackup;
  BackupEveryMessage backupEvery;

  /// Smart features analyse photos only while charging.
  bool analysisWhileChargingOnly;

  /// The user closed People's Who's who? card for good.
  bool whosWhoClosed;

  /// The people last picked in People's picker, latest first: its Recent row.
  List<String> recentPeople;
}

/// One setting changed, with its new value.
sealed class SettingChangeMessage {}

class SetDailyLimitMessage extends SettingChangeMessage {
  SetDailyLimitMessage({required this.limit});
  DailyLimitMessage limit;
}

class SetOnMobileMessage extends SettingChangeMessage {
  SetOnMobileMessage({required this.kind, required this.on});
  DataKindMessage kind;
  bool on;
}

class SetPreviewsWhileChargingOnlyMessage extends SettingChangeMessage {
  SetPreviewsWhileChargingOnlyMessage({required this.on});
  bool on;
}

class SetBackupsWhileChargingOnlyMessage extends SettingChangeMessage {
  SetBackupsWhileChargingOnlyMessage({required this.on});
  bool on;
}

class SetWhosWhoClosedMessage extends SettingChangeMessage {
  SetWhosWhoClosedMessage({required this.closed});
  bool closed;
}

/// The picker's Recent row is now [people], latest first.
class SetRecentPeopleMessage extends SettingChangeMessage {
  SetRecentPeopleMessage({required this.people});
  List<String> people;
}

class SetAnalysisWhileChargingOnlyMessage extends SettingChangeMessage {
  SetAnalysisWhileChargingOnlyMessage({required this.on});
  bool on;
}

class SetPreviewScopeMessage extends SettingChangeMessage {
  SetPreviewScopeMessage({required this.scope});
  PreviewScopeMessage scope;
}

/// [until] (epoch ms) only with [PauseKind.until].
class SetPauseMessage extends SettingChangeMessage {
  SetPauseMessage({required this.pause});
  PauseKind pause;
  int? until;
}

class SetOriginalCacheMessage extends SettingChangeMessage {
  SetOriginalCacheMessage({required this.bytes});
  int bytes;
}

class SetGroupByDateMessage extends SettingChangeMessage {
  SetGroupByDateMessage({required this.on});
  bool on;
}

class SetTimelineColumnsMessage extends SettingChangeMessage {
  SetTimelineColumnsMessage({required this.columns});
  int columns;
}

class SetSyncBackupMessage extends SettingChangeMessage {
  SetSyncBackupMessage({required this.value});
  SyncBackupMessage value;
}

@HostApi()
abstract class SettingsApi {
  @async
  void update(SettingChangeMessage change);

  /// Empty on Wi-Fi or offline, or when every kind it would use is allowed. Ask "Use mobile data?"
  /// only when it isn't empty, and pass the answer as the action's `onMobileData`.
  @async
  List<DataKindMessage> mobileConsentNeeded(NowActionMessage action);
}

@EventChannelApi()
abstract class SettingsEvents {
  SettingsMessage settings();
}
