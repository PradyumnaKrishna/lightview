// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/backup.dart';
import '../../domain/models/outcome.dart';
import '../../domain/models/sync.dart';
import '../../ui/format.dart';

/// Backup and restore's wording shared by several places, and text computed from values.
abstract final class BackupStrings {
  static const restore = 'Restore';
  static const restoring = 'Restoring…';

  static String restoringProgress(int read, int total) =>
      total > 0 ? '${formatBytes(read)} of ${formatBytes(total)} read' : '${formatBytes(read)} read';
  static String unexpected(String detail) => 'Something went wrong; nothing changed.\n\n$detail';
  static const passphrase = 'Passphrase';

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
    BackupLevel.data => 'Adds this backup\'s choices to this phone; nothing here is replaced.',
    BackupLevel.details => 'Adds this backup\'s choices and photo details to this phone; nothing here is replaced.',
    BackupLevel.complete =>
      'Adds this backup\'s choices, photo details and previews to this phone; nothing here is replaced.',
  };

  static String report(RestoreReport r) =>
      'Added ${r.marks} marks and ${r.albums} albums. ${r.inLibrary} are in the library; '
      '${r.waiting} will attach as indexing finds them.'
      '${r.contents > 0 ? ' Photo details came back for ${formatCount(r.contents)} files.' : ''}'
      '${r.skipped > 0 ? ' ${r.skipped} damaged entries skipped.' : ''}';

  // Google Drive
  static const drive = 'Google Drive';
  static const sameChoices = 'Same choices on all your devices';
  static const sameChoicesDetail =
      'Your favorites, archive, hidden items and albums stay the same on every phone and tablet signed in '
      'to this Google account. Light View keeps them in its own private folder in your Drive, encrypted with '
      'your backup passphrase. Your photos are never uploaded.';
  static const updateNow = 'Update now';
  static const enterPassphrase = 'Enter passphrase';

  /// Under the switch while it is on: a run's progress, its problem, or when it last finished.
  static String syncState(SyncStatus s) => switch ((s.progress, s.problem, s.lastSynced)) {
    ((:final done, :final total)?, _, _) => 'Updating · ${formatCount(done)} of ${formatCount(total)}',
    (null, final problem?, _) => syncProblem(problem),
    (null, null, final at?) => 'Up to date · updated ${formatWhen(at)}',
    (null, null, null) => 'Not updated yet',
  };

  static String syncProblem(SyncProblem p) => switch (p) {
    SyncProblem.signedOut => 'Sign in to Google Drive again to keep your devices up to date',
    SyncProblem.offline => 'Waiting for an internet connection',
    SyncProblem.noSpace => 'Your Google Drive is full; free some space to keep updating',
    SyncProblem.keyChanged =>
      'Another device replaced the key. Turn this off and on again, then enter your passphrase.',
    SyncProblem.passphraseChanged =>
      'Your backup passphrase was changed on another device. '
          'Enter the new one here to keep it the one you see and back up with.',
    SyncProblem.damaged => 'Some saved choices in Drive couldn\'t be read and were skipped',
    SyncProblem.unknown => 'Couldn\'t update; Light View will try again later',
  };

  static String turnedOn({required bool created}) => created
      ? 'Your choices are now saved in your Drive'
      : 'This phone now has the same choices as your other devices';

  // The guide shown before turning on.
  static const turnOnTitle = 'Same choices on all your devices?';
  static const turnOnKept =
      'Saved in your Drive: your favorites, archive, hidden items and albums, in Light View\'s own private '
      'folder, encrypted with your backup passphrase.';
  static const turnOnNotKept =
      'Not saved there: your photos are never uploaded, and settings such as previews and the daily limit '
      'stay on each device.';
  static const turnOnPassphrase =
      'Your other devices need the same backup passphrase to join. Without it, nobody can read what is saved.';
  static const turnOn = 'Turn on';

  static const turnOffTitle = 'Stop sharing choices with your other devices?';
  static const turnOffMessage =
      'Changes made here won\'t reach your other devices, and theirs won\'t reach this phone. '
      'Nothing is deleted, here or in Drive.';
  static const turnOff = 'Turn off';

  /// Asking for the passphrase of the library's data in Drive: on joining, or after it changed elsewhere.
  static const otherPassphrase =
      'Your choices in Drive use a different backup passphrase. '
      'Enter the one your other devices use; it becomes this phone\'s passphrase too.';
  static const changedPassphrase = 'Enter the backup passphrase your other devices use now.';
  static const wrongPassphrase = 'That isn\'t the passphrase your other device uses. Try again.';
  static const join = 'Continue';
  static const passphraseTakenUp = 'This phone now uses the same passphrase as your other devices';

  // Offered when this phone joined with a key whose passphrase it never knew.
  static const unknownAfterJoinTitle = 'Make a new backup passphrase?';
  static const unknownAfterJoin =
      'This phone joined with a key kept from before, so it can\'t show you your backup passphrase. '
      'Make a new one now: your other devices keep working, and new devices join with the new one.';
  static const makeNew = 'Make a new passphrase';
  static const notNow = 'Not now';

  // Backup passphrase
  static const passphraseTitle = 'Backup passphrase';
  static const passphraseSet = 'Your backup passphrase is set';
  static const passphraseNotSet = 'No backup passphrase yet';
  static const passphraseNotSetDetail =
      'Encrypted backup files and your choices in Drive need one. Light View makes it for you.';
  static const passphraseUnknown = 'This phone doesn\'t know your backup passphrase';
  static const passphraseUnknownDetail =
      'It was set before Light View kept passphrases, so it can\'t be shown. Make a new one to see it here.';
  static const passphraseUse =
      'Encrypted backup files and your choices in Drive use it. Restoring after a reinstall, or using your '
      'choices on another device, needs it, and nobody can recover it for you.';
  static const showPassphrase = 'Show passphrase';
  static const hidePassphrase = 'Hide passphrase';
  static const changePassphrase = 'Change passphrase';
  static const changeTitle = 'Change your backup passphrase?';
  static const changeMessage =
      'Your other devices keep working, and new devices join with the new passphrase. '
      'Backup files made before still need the old one, so keep it too.';
  static const change = 'Change';
  static const copied = 'Copied; cleared from the clipboard in a minute';

  /// [passphrase] in groups of five digits, as the user writes it down.
  static String grouped(String passphrase) => passphrase.replaceAllMapped(RegExp(r'(\d{5})(?=\d)'), (m) => '${m[1]} ');

  // Devices
  static String lastUpdated(DateTime at) => 'Last updated ${formatWhen(at)}';
  static const thisPhone = 'This phone';
  static const noAccess = 'Turn on Same choices on all your devices to see your devices here.';
  static const openBackup = 'Open Backup';
}
