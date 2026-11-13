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
enum MobileDataMessage { never, openedOnly, everything }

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
    required this.mobileData,
    required this.previewsWhileChargingOnly,
    required this.backupsWhileChargingOnly,
    required this.previewScope,
    required this.pause,
    required this.workInForeground,
    required this.originalCacheBytes,
    required this.groupByDate,
    required this.syncBackup,
    required this.backupEvery,
  });

  DailyLimitMessage dailyLimit;
  MobileDataMessage mobileData;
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
}

/// One setting changed, with its new value.
sealed class SettingChangeMessage {}

class SetDailyLimitMessage extends SettingChangeMessage {
  SetDailyLimitMessage({required this.limit});
  DailyLimitMessage limit;
}

class SetMobileDataMessage extends SettingChangeMessage {
  SetMobileDataMessage({required this.value});
  MobileDataMessage value;
}

class SetPreviewsWhileChargingOnlyMessage extends SettingChangeMessage {
  SetPreviewsWhileChargingOnlyMessage({required this.on});
  bool on;
}

class SetBackupsWhileChargingOnlyMessage extends SettingChangeMessage {
  SetBackupsWhileChargingOnlyMessage({required this.on});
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

class SetWorkInForegroundMessage extends SettingChangeMessage {
  SetWorkInForegroundMessage({required this.on});
  bool on;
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

class SetBackupEveryMessage extends SettingChangeMessage {
  SetBackupEveryMessage({required this.value});
  BackupEveryMessage value;
}

@HostApi()
abstract class SettingsApi {
  @async
  void update(SettingChangeMessage change);
}

@EventChannelApi()
abstract class SettingsEvents {
  SettingsMessage settings();
}
