// SPDX-License-Identifier: GPL-3.0-or-later
/// Backup's wording shared by several pages.
///
/// One noun, "backup", for a dated backup in Drive and a backup file; "albums and
/// favorites" for what the user made; "recovery key" after Signal and Ente.
library;

import '../../domain/models/backup.dart';
import '../../domain/models/library_status.dart';
import '../../domain/models/settings.dart';
import '../../domain/models/sync.dart';
import '../../ui/format.dart';

/// What a backup holds, in a file or in Drive: the same three labels wherever a level shows.
String backupLevelName(BackupLevel l) => switch (l) {
  BackupLevel.data => 'Albums and favorites',
  BackupLevel.details => 'With photo details',
  BackupLevel.complete => 'With details and previews',
};

/// A sync [stage]'s work, as the work notification titles it, with what is [left] of it when counted.
///
/// [stage] must be one of sync's ([Stage.isSync]); any other throws an [ArgumentError].
String syncWorkText(Stage stage, int? left) {
  final what = switch (stage) {
    Stage.keys => 'Checking the library\'s keys',
    Stage.choices => 'Updating albums and favorites',
    Stage.fetch => 'Downloading from your backup',
    Stage.upload => 'Backing up to Drive',
    Stage.copy => 'Saving today\'s backup',
    Stage.walk ||
    Stage.details ||
    Stage.local ||
    Stage.previews => throw ArgumentError.value(stage, 'stage', 'not sync\'s'),
  };
  return left != null ? '$what · ${formatCount(left)} left' : what;
}

/// What a stage with work waits for.
String stageWaitText(StageWait w) => switch (w) {
  StageWait.paused => 'Paused',
  StageWait.signedOut => 'Signed out of Google',
  StageWait.storageLow => 'Waiting for storage space',
  StageWait.batteryLow => 'Waiting for the battery to charge',
  StageWait.offline => 'Waiting for a connection',
  StageWait.wifi => 'Waiting for Wi-Fi',
  StageWait.charger => 'Waiting for the charger',
  StageWait.dailyLimit => 'Today\'s data limit reached',
  StageWait.needsPassphrase => 'Needs your recovery key',
};

/// The user's words for [p]; [device] names the device it is about, when it is about one.
String syncProblemText(SyncProblem p, [String? device]) => switch (p) {
  SyncProblem.signedOut => 'Signed out of Google',
  SyncProblem.offline => 'Waiting for a connection',
  SyncProblem.noSpace => 'Google Drive is full',
  SyncProblem.keyChanged => 'Backup was restarted on another device · turn it off and on here',
  SyncProblem.damaged => 'Some backup data couldn\'t be read',
  SyncProblem.needsUpdate => 'Update Light View on ${device ?? 'your other device'} to keep backing up',
  SyncProblem.rollback => '${device ?? 'A device'}\'s backup went back to an older state',
  SyncProblem.libraryDeleted => switch (device) {
    final d? => 'Backup in Drive was deleted from $d. Albums and favorites here stay.',
    null => 'Light View\'s data in Drive was deleted. Albums and favorites here stay.',
  },
  SyncProblem.unknown => 'Couldn\'t back up · will try again',
};

/// How often a dated backup is saved to Drive: on its own row and under Backups in Drive.
String backupEveryName(BackupEvery e) => switch (e) {
  BackupEvery.daily => 'Daily',
  BackupEvery.weekly => 'Weekly',
};
