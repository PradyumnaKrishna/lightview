// SPDX-License-Identifier: GPL-3.0-or-later
import 'outcome.dart';

enum BackupLevel { data, details, complete }

/// A backup's progress, ending in [BackupSaved] or [BackupFailed].
sealed class BackupEvent {
  const BackupEvent();
}

/// [done] of [total] files' data written.
final class BackupWriting extends BackupEvent {
  const BackupWriting(this.done, this.total);
  final int done;
  final int total;
}

final class BackupSaved extends BackupEvent {
  const BackupSaved(this.path);
  final String path;
}

final class BackupFailed extends BackupEvent {
  const BackupFailed(this.cause);
  final Cause cause;
}

/// Opened read-only.
typedef PickedFile = ({String uri, String name});

/// What a picked restore file is, read before anything changes.
sealed class RestoreFile {
  const RestoreFile();
}

/// A backup this app can restore: [made] by [device] running Light View [appVersion],
/// [bytes] uncompressed, of the library [folders] (by name); it holds [choices] choice
/// operations and the kept data of [contents] files.
final class BackupFile extends RestoreFile {
  const BackupFile({
    required this.made,
    required this.bytes,
    required this.level,
    required this.device,
    required this.appVersion,
    required this.folders,
    required this.choices,
    required this.contents,
  });
  final DateTime made;
  final int bytes;
  final BackupLevel level;
  final String device;
  final String appVersion;
  final List<String> folders;
  final int choices;
  final int contents;
}

final class LockedFile extends RestoreFile {
  const LockedFile({required this.wrong});
  final bool wrong;
}

/// Not a backup this app restores, or a damaged one, which [reason] explains for the user
/// (made by a newer app, or a much older one); or one that couldn't be read for [cause] (no
/// [reason] then). Nothing changes.
final class UnusableFile extends RestoreFile {
  const UnusableFile({this.reason, this.cause = Cause.unreadable});
  final String? reason;
  final Cause cause;
}

/// [waiting] fingerprints attach as indexing finds them; [skipped] damaged entries were left out.
typedef RestoreReport = ({int marks, int albums, int inLibrary, int waiting, int contents, int skipped});

/// What reading the recovery key found.
sealed class PassphraseRead {
  const PassphraseRead();
}

final class PassphraseShown extends PassphraseRead {
  const PassphraseShown(this.text);
  final String text;
}

/// The screen lock didn't pass in the last two minutes: ask again, then read again.
final class PassphraseLocked extends PassphraseRead {
  const PassphraseLocked();
}

/// This device doesn't know it (set before keys were kept, or lost with the screen lock).
final class PassphraseUnknown extends PassphraseRead {
  const PassphraseUnknown();
}
