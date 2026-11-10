// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:math';

import '../../domain/models/backup.dart';
import '../../domain/models/outcome.dart';
import '../../domain/models/sync.dart';
import '../../ui/format.dart';

/// Backup and restore's wording shared by several places, and text computed from values.
abstract final class BackupStrings {
  static const restore = 'Restore';
  static const restoring = 'Restoring…';
  static const restored = 'Restored';
  static const restoreTitle = 'Restore this backup?';
  static const restoreReason = 'Restore a backup';
  static const readingBackup = 'Reading the backup';
  static const lockedBackup = 'This backup was encrypted on another device. Enter the recovery key it was made with.';
  static const open = 'Open';
  static const backupReason = 'Back up your library';
  static const backingUp = 'Backing up…';
  static const backupFailed = 'Backup failed';

  /// The library folders a backup was made of, listed under its description.
  static String folders(List<String> folders) =>
      ['Of the library folders:', for (final f in folders) '· $f'].join('\n');

  static String restoringProgress(int read, int total) =>
      total > 0 ? '${formatBytes(read)} of ${formatBytes(total)} read' : '${formatBytes(read)} read';
  static String unexpected(String detail) => 'Something went wrong; nothing changed.\n\n$detail';
  static const passphrase = 'Recovery key';

  static String level(BackupLevel l) => switch (l) {
    BackupLevel.data => 'Choices only',
    BackupLevel.details => 'Choices and photo details',
    BackupLevel.complete => 'Everything, with previews',
  };

  static String levelDetail(BackupLevel l, int bytes) => switch (l) {
    BackupLevel.data => 'Favorites, archive, hidden and albums · ${formatBytes(bytes)}',
    BackupLevel.details => 'Also what was read from each photo, so it never downloads again · ${formatBytes(bytes)}',
    BackupLevel.complete => 'Also the previews, so none download again · ${formatBytes(bytes)}',
  };

  static String progress(BackupWriting p) => '${formatCount(p.done)} of ${formatCount(p.total)} files';

  static String failed(Cause cause) => switch (cause) {
    Cause.noSpace => 'The phone is out of space; nothing was saved.',
    Cause.noPermission => 'Light View can\'t write to Downloads; nothing was saved.',
    Cause.unreadable => 'The file couldn\'t be read; nothing changed.',
    Cause.offline || Cause.signedOut || Cause.unknown => 'Something went wrong; nothing changed.',
  };
  static String saved(String path) => 'Saved to $path';

  /// What a backup is, for the user to recognise it before restoring.
  static String describe(BackupFile b) =>
      'Made ${formatDay(b.made)} on ${b.device} · ${level(b.level)} · ${formatBytes(b.bytes)}';

  /// What restoring [l] adds; never a replacement.
  static String merges(BackupLevel l) => switch (l) {
    BackupLevel.data => 'Adds this backup\'s choices to this device; nothing here is replaced.',
    BackupLevel.details => 'Adds this backup\'s choices and photo details to this device; nothing here is replaced.',
    BackupLevel.complete =>
      'Adds this backup\'s choices, photo details and previews to this device; nothing here is replaced.',
  };

  static String report(RestoreReport r) =>
      'Added ${r.marks} marks and ${r.albums} albums. ${r.inLibrary} are in the library; '
      '${r.waiting} will attach as indexing finds them.'
      '${r.contents > 0 ? ' Photo details came back for ${formatCount(r.contents)} files.' : ''}'
      '${r.skipped > 0 ? ' ${r.skipped} damaged entries skipped.' : ''}';

  // Sync (Google Drive). Wording after Apple's "Sync this device" and Signal's and Ente's
  // "recovery key"; "Sync" always says what syncs and that photos aren't uploaded.
  static const drive = 'Google Drive';
  static const sameChoices = 'Sync this device';
  static const sameChoicesDetail =
      'Keeps favorites, albums, archive and hidden items the same on your devices. '
      'Photos aren\'t uploaded.';

  /// Under Backup in Settings › Library: whether sync is [on].
  static String sameChoicesState({required bool on}) => on ? 'Sync is on' : 'Sync is off';
  static const updateNow = 'Sync now';
  static const enterPassphrase = 'Enter new key';

  /// Under the switch while it is on: a run's progress, its problem, or when it last finished.
  static String syncState(SyncStatus s) => switch ((s.progress, s.problem, s.lastSynced)) {
    ((:final done, :final total)?, _, _) => 'Syncing · ${formatCount(done)} of ${formatCount(total)}',
    (null, final problem?, _) => syncProblem(problem),
    (null, null, final at?) => 'Up to date · ${formatWhen(at)}',
    (null, null, null) => 'Not synced yet',
  };

  static String syncProblem(SyncProblem p) => switch (p) {
    SyncProblem.signedOut => 'Signed out of Google · Sign in to keep syncing',
    SyncProblem.offline => 'Offline · Will sync when you\'re back online',
    SyncProblem.noSpace => 'Google Drive is full · Free up space to keep syncing',
    SyncProblem.keyChanged => 'Sync was reset on another device · Turn sync off and on, then enter your recovery key',
    SyncProblem.passphraseChanged => 'Recovery key changed on another device · Enter the new key',
    SyncProblem.damaged => 'Couldn\'t read some sync data in Drive · It was skipped',
    SyncProblem.unknown => 'Couldn\'t sync · Light View will try again',
  };

  static String turnedOn({required bool created}) =>
      created ? 'Sync is on' : 'Sync is on · this device now matches your others';

  // Turning on.
  static const turnOnTitle = 'Sync this device?';
  static const turnOnKept =
      'Your favorites, albums, archive and hidden items are saved in a private Light View folder in your '
      'Google Drive, encrypted with your recovery key.';
  static const turnOnNotKept = 'Your photos aren\'t uploaded or copied.';
  static const turnOn = 'Turn on';
  static const turnOnReason = 'Sync this device';

  static const turnOffTitle = 'Stop syncing this device?';
  static const turnOffMessage =
      'Your choices stay on this device and in Drive. Changes here won\'t reach your other devices, '
      'and theirs won\'t reach this one.';
  static const turnOff = 'Turn off';

  /// Asking for the recovery key of the library's data in Drive: on joining, or after it changed elsewhere.
  static const otherPassphrase =
      'This Google account already syncs from another device. Enter the recovery key shown in Light View '
      'there, under Settings › Library › Backup › Recovery key.';
  static const changedPassphrase =
      'The recovery key was changed on another device. Enter the new one, from Recovery key on that device.';
  static const wrongPassphrase = 'Incorrect recovery key. Check it and try again.';
  static const join = 'Continue';
  static const passphraseTakenUp = 'This device now uses the new recovery key';

  // The way out when the recovery key is lost: deleting the sync data in Drive.
  static const forgot = 'Forgot recovery key?';
  static const forgotTitle = 'Forgot your recovery key?';
  static const forgotMessage =
      'Without it, the sync data in Drive can\'t be read, and nobody can recover it. '
      'You can delete it and start again with a new key.';
  static const forgotAction = 'Continue';
  static const deleteDriveData = 'Delete sync data in Drive';
  static const deleteDriveDataTitle = 'Delete sync data in Drive?';
  static const deleteDriveDataMessage =
      'Deletes the synced choices and device list from Light View\'s private folder in your Drive, and '
      'turns off sync on this device. Nothing else in your Drive is touched, and the choices on this device '
      'stay. Backup files made with the old key still need it.';
  static const delete = 'Delete';
  static const driveDataDeleted = 'Sync data in Drive deleted';
  static const deleteFailedTitle = 'Couldn\'t delete all sync data in Drive';
  static const turnOnAgainTitle = 'Turn sync on again?';
  static const turnOnAgain = 'Light View makes a new recovery key. Your other devices join with it.';

  // Offered when this device joined with a key whose recovery key it never knew.
  static const unknownAfterJoinTitle = 'Make a new recovery key?';
  static const unknownAfterJoin =
      'This device joined with a key kept from before, so it can\'t show your recovery key. Make a new one: '
      'your other devices keep syncing, and new devices join with it.';
  static const makeNew = 'Make a new recovery key';

  // Recovery key
  static const passphraseTitle = 'Recovery key';
  static const passphraseSet = 'Your recovery key is set';
  static const passphraseNotSet = 'No recovery key yet';
  static const passphraseNotSetDetail = 'Sync and encrypted backups need one. Light View makes it for you.';
  static const passphraseUnknown = 'This device can\'t show your recovery key';
  static const passphraseUnknownDetail =
      'It was made before Light View kept recovery keys. Make a new one to see it here.';
  static const passphraseUse =
      'Needed to sync a new device and to restore encrypted backups. Light View can\'t recover it for you.';
  static const showPassphrase = 'Show recovery key';
  static const showReason = 'Show your recovery key';
  static const changePassphrase = 'Change recovery key';
  static const changeReason = 'Change your recovery key';
  static const changeTitle = 'Change your recovery key?';
  static const changeMessage =
      'Your other devices keep syncing, and new devices join with the new key. '
      'Backup files made before still need the old one.';
  static const change = 'Change';
  static const copied = 'Copied · cleared from the clipboard in a minute';
  static const tapToCopy = 'Tap to copy';
  static const unlockAgain = 'Unlock again to show your recovery key';
  static const gotIt = 'Got it';

  static const yourPassphraseTitle = 'Your recovery key';

  // A new recovery key, shown once it is made.
  static const newPassphraseTitle = 'Your new recovery key';
  static const newPassphraseMessage =
      'Save it somewhere safe, like a password manager. Your other devices will ask for it. '
      'You can see it again under Recovery key.';

  /// [passphrase] as the user writes it down: in groups of four, or of five for the 30
  /// digits of a passphrase made before letters were used.
  static String grouped(String passphrase) {
    final size = RegExp(r'^\d{30}$').hasMatch(passphrase) ? 5 : 4;
    return [for (var i = 0; i < passphrase.length; i += size) passphrase.substring(i, min(i + size, passphrase.length))]
        .join(' ');
  }

  // Devices
  static const devicesTitle = 'Synced devices';
  static String lastUpdated(DateTime at) => 'Last synced ${formatWhen(at)}';
  static const thisPhone = 'This device';
  static const noAccess = 'Turn on Sync this device to see your synced devices here.';
  static const openBackup = 'Open Backup';
}
