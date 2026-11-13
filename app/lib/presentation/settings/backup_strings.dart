// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:math';

import '../../domain/models/backup.dart';
import '../../domain/models/library_status.dart';
import '../../domain/models/outcome.dart';
import '../../domain/models/sync.dart';
import '../../ui/format.dart';

/// Backup and restore's wording shared by several places, and text computed from values.
abstract final class BackupStrings {
  static const restore = 'Restore';

  /// The library folders a backup was made of, listed under its description.
  static String folders(List<String> folders) =>
      ['Of the library folders:', for (final f in folders) '· $f'].join('\n');

  static String restoringProgress(int read, int total) =>
      total > 0 ? '${formatBytes(read)} of ${formatBytes(total)} read' : '${formatBytes(read)} read';
  static String unexpected(String detail) => 'Something went wrong; nothing changed.\n\n$detail';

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
    BackupLevel.data => 'Adds its choices. Nothing here is replaced.',
    BackupLevel.details => 'Adds its choices and photo details. Nothing here is replaced.',
    BackupLevel.complete => 'Adds its choices, photo details and previews. Nothing here is replaced.',
  };

  static String report(RestoreReport r) =>
      'Added ${r.marks} marks and ${r.albums} albums. ${r.inLibrary} are in the library; '
      '${r.waiting} will attach as indexing finds them.'
      '${r.contents > 0 ? ' Photo details came back for ${formatCount(r.contents)} files.' : ''}'
      '${r.skipped > 0 ? ' ${r.skipped} damaged entries skipped.' : ''}';

  // Sync (Google Drive). Wording after Apple's "Sync this device" and Signal's and Ente's
  // "recovery key"; "Sync" always says what syncs and that photos aren't uploaded.

  /// Under Backup in Settings › Library: whether sync is [on].
  static String sameChoicesState({required bool on}) => on ? 'Sync is on' : 'Sync is off';

  /// Under Sync now: paused; the sync stage running in the background ([library]) and how
  /// far it is; a problem only the user can fix; why sync's work waits; or when it last
  /// finished.
  static String syncState(SyncStatus s, LibraryStatus? library, {required bool paused}) {
    if (paused) return 'Paused';
    if (library?.running case (:final stage, :final done, :final total) when stage.isSync) {
      final what = switch (stage) {
        Stage.unlock => 'Checking your recovery key',
        Stage.fetch => 'Getting copies from Drive',
        Stage.upload => 'Backing up to Drive',
        Stage.copy => 'Saving a copy to Drive',
        _ => 'Syncing',
      };
      return total > 0 ? '$what · ${formatCount(done)} of ${formatCount(total)}' : what;
    }
    if (s.problem case final problem? when problem.needsOwner) return syncProblem(problem, s.problemDevice);
    final waiting = library?.stages.where((st) => st.stage.isSync && st.waiting != null).firstOrNull?.waiting;
    return switch ((waiting, s.problem, s.lastSynced)) {
      (final wait?, _, _) => switch (wait) {
        StageWait.paused => 'Paused',
        StageWait.signedOut => 'Signed out of Google',
        StageWait.storageLow => 'Waiting for storage space',
        StageWait.offline => 'Waiting for a connection',
        StageWait.wifi => 'Waiting for Wi-Fi',
        StageWait.charger => 'Waiting for the charger',
        StageWait.dailyLimit => 'Today\'s data limit reached',
        StageWait.needsPassphrase => 'Needs your recovery key',
      },
      (null, final problem?, _) => syncProblem(problem, s.problemDevice),
      (null, null, final at?) => lastUpdated(at),
      (null, null, null) => 'Not synced yet',
    };
  }

  /// The user's words for [p]; [device] names the device it is about, when it is about one.
  static String syncProblem(SyncProblem p, [String? device]) => switch (p) {
    SyncProblem.signedOut => 'Signed out of Google',
    SyncProblem.offline => 'Waiting for a connection',
    SyncProblem.noSpace => 'Google Drive is full',
    SyncProblem.keyChanged => 'Sync was reset on another device · turn it off and on',
    SyncProblem.passphraseChanged => 'Recovery key changed on another device',
    SyncProblem.damaged => 'Some sync data couldn\'t be read',
    SyncProblem.needsUpdate => 'Update Light View on ${device ?? 'your other device'} to keep backing up',
    SyncProblem.rollback => 'Sync data from ${device ?? 'a device'} went back to an older state',
    SyncProblem.unknown => 'Couldn\'t sync · will try again',
  };

  /// What this device copies to Drive beside its choices: on its row and in its picker.
  static String alsoBackUp(BackupLevel l) => switch (l) {
    BackupLevel.data => 'None',
    BackupLevel.details => 'Photo details',
    BackupLevel.complete => 'Photo details and previews',
  };

  /// Under the recovery key's field when the one entered doesn't open the library's data or a backup file.
  static const wrongPassphrase = 'Incorrect recovery key';

  // Offered when this device joined with a key whose recovery key it never knew.
  static const makeNew = 'Make a new recovery key';

  static const passphraseTitle = 'Recovery key';

  /// [passphrase] as the user writes it down: in groups of four, or of five for the 30
  /// digits of a passphrase made before letters were used.
  static String grouped(String passphrase) {
    final size = RegExp(r'^\d{30}$').hasMatch(passphrase) ? 5 : 4;
    return [for (var i = 0; i < passphrase.length; i += size) passphrase.substring(i, min(i + size, passphrase.length))]
        .join(' ');
  }

  static String lastUpdated(DateTime at) => 'Last synced ${formatWhen(at)}';
}
