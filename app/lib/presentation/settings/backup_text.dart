// SPDX-License-Identifier: GPL-3.0-or-later
/// "Collections" for what the user made (albums, favorites, archive and hidden), and
/// "sync" only for keeping them the same on every device; "backup" only for photo details
/// and previews kept in Drive, and for a backup file.
library;

import '../../domain/models/backup.dart';
import '../../domain/models/library_status.dart';
import '../../domain/models/sync.dart';
import '../../ui/format.dart';

/// What a backup file holds: the same three labels wherever a file's level shows.
String backupLevelName(BackupLevel l) => switch (l) {
  BackupLevel.data => 'Collections',
  BackupLevel.details => 'With photo details',
  BackupLevel.complete => 'With details and previews',
};

/// What this device backs up to Drive beside its synced collections: the Backup row's
/// value and its dialog's options.
String backupChoiceName(BackupLevel l) => switch (l) {
  BackupLevel.data => 'Off',
  BackupLevel.details => 'Photo details',
  BackupLevel.complete => 'Details and previews',
};

/// A sync [stage]'s work, as the work notification titles it, with what is [left] of it when counted.
///
/// [stage] must be one of sync's ([Stage.isSync]); any other throws an [ArgumentError].
String syncWorkText(Stage stage, int? left) {
  final what = switch (stage) {
    Stage.keys => 'Checking the library\'s keys',
    Stage.choices => 'Syncing collections',
    Stage.fetchDetails => 'Getting details from your backup',
    Stage.fetchPreviews => 'Getting previews from your backup',
    Stage.upload => 'Backing up details and previews',
    Stage.copy => 'Saving a restore point',
    Stage.walk ||
    Stage.details ||
    Stage.local ||
    Stage.previews ||
    Stage.analysis => throw ArgumentError.value(stage, 'stage', 'not sync\'s'),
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
  StageWait.systemJob => 'Starts when Android runs it',
  StageWait.memory => 'Waiting for memory',
  StageWait.hot => 'Waiting for the phone to cool',
};

/// The user's words for [p]; [device] names the device it is about, when it is about one.
String syncProblemText(SyncProblem p, [String? device]) => switch (p) {
  SyncProblem.signedOut => 'Signed out of Google',
  SyncProblem.offline => 'Waiting for a connection',
  SyncProblem.noSpace => 'Google Drive is full',
  SyncProblem.keyChanged => 'Sync was restarted on another device · turn it off and on here',
  SyncProblem.damaged => 'Some sync data couldn\'t be read',
  SyncProblem.needsUpdate => 'Update Light View on ${device ?? 'your other device'} to keep syncing',
  SyncProblem.rollback => '${device ?? 'A device'}\'s collections went back to an older state',
  SyncProblem.libraryDeleted => switch (device) {
    final d? => 'Sync data in Drive was deleted from $d. Collections here stay.',
    null => 'Light View\'s data in Drive was deleted. Collections here stay.',
  },
  SyncProblem.unknown => 'Couldn\'t sync · will try again',
};
