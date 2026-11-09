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

  static const keepInStep = 'Keep this phone in step';
  static const keepInStepDetail =
      'Favorites, archive, hidden and albums are the same on every device signed in to this Google account. '
      'They are kept encrypted with your backup passphrase in Light View\'s hidden folder in your Drive. '
      'Photos are never copied.';

  /// Under the switch while sync is on: its problem, or when it last finished.
  static String syncState(SyncStatus s) => switch ((s.problem, s.lastSynced)) {
    (final problem?, _) => syncProblem(problem),
    (null, final at?) => 'Synced ${formatWhen(at)}',
    (null, null) => 'Not synced yet',
  };

  static String syncProblem(SyncProblem p) => switch (p) {
    SyncProblem.signedOut => 'Sign in to Drive again',
    SyncProblem.offline => 'Waiting for a connection',
    SyncProblem.noSpace => 'Your Drive is full',
    SyncProblem.keyChanged => 'The passphrase or key changed on another device; turn sync off and on to enter it',
    SyncProblem.damaged => 'Some files on Drive were damaged and left out',
    SyncProblem.unknown => 'Couldn\'t sync',
  };

  static String turnedOn({required bool created}) =>
      created ? 'Your choices are now kept on Drive' : 'This phone is in step';

  static String lastSynced(DateTime at) => 'Last synced ${formatWhen(at)}';
}
